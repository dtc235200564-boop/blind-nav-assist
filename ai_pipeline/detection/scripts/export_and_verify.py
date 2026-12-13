"""Export YOLO26n sang LiteRT (.tflite FP32) và xác minh tensor cho Android (TV3).

Tự động sinh 2 file bàn giao chuẩn:
  1. `detector_vn12_spec.json` (input_shape NCHW, output_shape [1, 16, N], coord_format)
  2. `classes_android.json` (đồng bộ trực tiếp từ `ai_pipeline/classes.yaml`)
"""

from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import yaml


def build_classes_android_payload(classes_yaml_path: Path) -> dict[str, Any]:
    raw = yaml.safe_load(classes_yaml_path.read_text(encoding="utf-8"))
    num_classes = int(raw["num_classes"])
    classes_map = {int(k): v for k, v in raw["classes"].items()}
    items = []
    for cid in range(num_classes):
        meta = classes_map[cid]
        items.append(
            {
                "id": cid,
                "name": meta["name"],
                "label_vi": meta["label_vi"],
                "tier": int(meta["tier"]),
                "risk_weight": float(meta["risk_weight"]),
                "audio_clip": meta["audio_clip"],
                "ground_contact": bool(meta["ground_contact"]),
                "step_memory": bool(meta["step_memory"]),
                "coco_id": meta.get("coco_id"),
            }
        )
    return {
        "version": str(raw.get("version", "1.0")),
        "num_classes": num_classes,
        "default_imgsz": int(raw.get("default_imgsz", 512)),
        "classes": items,
    }


def _load_tflite_interpreter(model_path: Path):
    try:
        from ai_edge_litert.interpreter import Interpreter  # type: ignore
    except ImportError:
        import tensorflow as tf  # type: ignore

        Interpreter = tf.lite.Interpreter
    interp = Interpreter(model_path=str(model_path))
    interp.allocate_tensors()
    return interp


def inspect_exported_tflite(
    model_path: Path,
    imgsz: int,
    sample_image: Path | None = None,
) -> dict[str, Any]:
    """Xác minh input/output shape, layout NCHW/NHWC và thang tọa độ trên 1 ảnh thật."""
    interp = _load_tflite_interpreter(model_path)
    in_det = interp.get_input_details()[0]
    out_det = interp.get_output_details()[0]
    in_shape = [int(x) for x in in_det["shape"]]
    out_shape = [int(x) for x in out_det["shape"]]

    is_nchw = len(in_shape) == 4 and in_shape[1] == 3
    if sample_image is not None and sample_image.exists():
        bgr = cv2.imread(str(sample_image))
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        resized = cv2.resize(rgb, (imgsz, imgsz)).astype(np.float32) / 255.0
    else:
        resized = np.full((imgsz, imgsz, 3), 0.5, dtype=np.float32)

    inp = np.transpose(resized, (2, 0, 1))[None, ...] if is_nchw else resized[None, ...]
    interp.set_tensor(in_det["index"], inp.astype(in_det["dtype"]))
    interp.invoke()
    out = interp.get_tensor(out_det["index"])[0]

    # Hỗ trợ cả [C, N] và [N, C]
    channels_first = out.shape[0] < out.shape[1]
    mat = out if channels_first else out.T
    num_classes = int(mat.shape[0] - 4)
    scores = mat[4:, :].max(axis=0)
    best_i = int(np.argmax(scores))
    best_box = [float(x) for x in mat[:4, best_i]]
    coord_mode = "pixel_0_imgsz" if max(best_box) > 1.5 else "normalized_0_1"

    return {
        "file": model_path.name,
        "input_shape": in_shape,
        "input_layout": "NCHW" if is_nchw else "NHWC",
        "input_dtype": str(in_det["dtype"]),
        "input_range": "float32 [0.0, 1.0] RGB",
        "output_shape": out_shape,
        "output_layout": f"[1, {mat.shape[0]}, {mat.shape[1]}] -> rows 0..3: [cx, cy, w, h], rows 4..{mat.shape[0]-1}: {num_classes} class scores",
        "num_classes": num_classes,
        "coord_format": coord_mode,
        "requires_nms_on_android": True,
    }


def export_model(
    weights_path: Path,
    output_dir: Path,
    classes_yaml_path: Path,
    imgsz: int = 512,
    quantize: str | None = None,
    sample_image: Path | None = None,
    out_prefix: str = "yolo26n_vn12",
) -> Path:
    from ultralytics import YOLO

    output_dir.mkdir(parents=True, exist_ok=True)
    model = YOLO(str(weights_path))

    export_kwargs: dict[str, Any] = {"format": "litert", "imgsz": imgsz}
    if quantize is not None:
        export_kwargs["quantize"] = int(quantize) if quantize.isdigit() else quantize
    exported_path = Path(model.export(**export_kwargs))

    suffix = f"_{quantize}" if quantize else "_fp32"
    dst_model = output_dir / f"{out_prefix}_{imgsz}{suffix}.tflite"
    shutil.copy2(exported_path, dst_model)

    variant_info = inspect_exported_tflite(dst_model, imgsz=imgsz, sample_image=sample_image)
    classes_payload = build_classes_android_payload(classes_yaml_path)

    spec_doc = {
        "model_family": "yolo26n",
        "stage": "vn12_final",
        "target_device": "OnePlus Ace 3V (Snapdragon 7+ Gen 3)",
        "conf_threshold": 0.30,
        "iou_nms_threshold": 0.45,
        "num_classes": classes_payload["num_classes"],
        "classes": {str(c["id"]): c["label_vi"] for c in classes_payload["classes"]},
        "variant": variant_info,
    }

    spec_path = output_dir / f"{out_prefix}_spec.json"
    spec_path.write_text(json.dumps(spec_doc, ensure_ascii=False, indent=2), encoding="utf-8")

    android_classes_path = output_dir / "classes_android.json"
    android_classes_path.write_text(json.dumps(classes_payload, ensure_ascii=False, indent=2), encoding="utf-8")
    return dst_model


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[3]
    parser = argparse.ArgumentParser(description="Export YOLO26n sang LiteRT (.tflite) & tạo spec JSON cho TV3.")
    parser.add_argument("--weights", type=Path, required=True, help="Đường dẫn file .pt đã fine-tune.")
    parser.add_argument("-o", "--output", type=Path, required=True, help="Thư mục xuất .tflite và spec JSON.")
    parser.add_argument("--classes", type=Path, default=repo_root / "ai_pipeline" / "classes.yaml")
    parser.add_argument("--imgsz", type=int, default=512, help="Kích thước ảnh đầu vào (mặc định: 512 cho Ace 3V).")
    parser.add_argument("--quantize", type=str, default=None, help="Bỏ trống=FP32 (khuyên dùng GPU); hoặc 'w8a32'.")
    parser.add_argument("--sample-image", type=Path, default=None, help="Ảnh thật kiểm tra thang tọa độ.")
    parser.add_argument("--prefix", type=str, default="yolo26n_vn12")
    args = parser.parse_args(argv)

    dst = export_model(
        weights_path=args.weights,
        output_dir=args.output,
        classes_yaml_path=args.classes,
        imgsz=args.imgsz,
        quantize=args.quantize,
        sample_image=args.sample_image,
        out_prefix=args.prefix,
    )
    print(f"[OK] Đã xuất & kiểm chứng: {dst}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
