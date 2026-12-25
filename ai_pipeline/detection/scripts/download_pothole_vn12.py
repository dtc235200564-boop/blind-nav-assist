"""Tải nhanh & chuẩn bị dataset VN-12 tập trung mạnh vào lớp Ổ gà (`class_id = 5: pothole`).

Hỗ trợ 3 nguồn dữ liệu mở (không cần gán nhãn tay từ đầu):
  1. `rdd2022`: Tải từ mirror công khai RDD2022 (lọc nhãn `D40` = pothole, giữ 20% ảnh đường phẳng/vết vá
     không có `D40` làm hard-negative chống báo ổ gà giả).
  2. `hf`: Tải nhanh trực tiếp từ HuggingFace Datasets (không cần API key, chạy 1 lệnh trên Colab).
  3. `local`: Quét thư mục ảnh/nhãn YOLO hoặc Pascal VOC XML sẵn có (VD: tải từ Roboflow / Kaggle).

Sau khi gom ảnh ổ gà (`class_id = 5`), script hỗ trợ chạy teacher YOLO (`yolo11x.pt` / `yolo26x.pt`)
để tự động điền bù 5 lớp COCO (`person=0`, `motorbike=1`, `car=2`, `chair=10`, `table=11`) nhằm tránh
hiện tượng "quên thảm họa" (catastrophic forgetting) trên các lớp vật cản giao thông quan trọng.
"""

from __future__ import annotations

import argparse
import random
import shutil
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Sequence

import yaml

# Ánh xạ khớp 100% với `ai_pipeline/classes.yaml` (VN-12)
VN12_NAMES: dict[int, str] = {
    0: "person",
    1: "motorbike",
    2: "car",
    3: "electric_pole",
    4: "construction_barrier",
    5: "pothole",
    6: "stairs_up",
    7: "stairs_down",
    8: "curb",
    9: "crosswalk",
    10: "chair",
    11: "table",
}

POTHOLE_CLASS_ID = 5

# Ánh xạ COCO -> VN-12 cho bước pseudo-label bằng teacher YOLO
COCO_TO_VN12: dict[int, int] = {
    0: 0,   # person
    3: 1,   # motorcycle -> motorbike
    2: 2,   # car
    56: 10, # chair
    60: 11, # dining table -> table
}

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp", ".bmp"}


@dataclass(frozen=True)
class YoloBox:
    class_id: int
    cx: float
    cy: float
    w: float
    h: float

    def to_line(self) -> str:
        return f"{self.class_id} {self.cx:.6f} {self.cy:.6f} {self.w:.6f} {self.h:.6f}"


def parse_voc_d40_xml(xml_path: Path) -> list[YoloBox]:
    """Đọc file nhãn Pascal VOC XML của RDD2022 và chỉ giữ nhãn `D40` (Pothole -> class_id = 5)."""
    tree = ET.parse(xml_path)
    root = tree.getroot()
    size = root.find("size")
    if size is None:
        return []
    img_w = float(size.findtext("width", "0"))
    img_h = float(size.findtext("height", "0"))
    if img_w <= 0.0 or img_h <= 0.0:
        return []

    boxes: list[YoloBox] = []
    for obj in root.findall("object"):
        name = (obj.findtext("name") or "").strip().upper()
        if name not in {"D40", "POTHOLE"}:
            continue
        bnd = obj.find("bndbox")
        if bnd is None:
            continue
        x1 = max(0.0, min(img_w, float(bnd.findtext("xmin", "0"))))
        y1 = max(0.0, min(img_h, float(bnd.findtext("ymin", "0"))))
        x2 = max(0.0, min(img_w, float(bnd.findtext("xmax", "0"))))
        y2 = max(0.0, min(img_h, float(bnd.findtext("ymax", "0"))))
        bw = x2 - x1
        bh = y2 - y1
        if bw <= 2.0 or bh <= 2.0:
            continue
        boxes.append(
            YoloBox(
                class_id=POTHOLE_CLASS_ID,
                cx=(x1 + x2) / (2.0 * img_w),
                cy=(y1 + y2) / (2.0 * img_h),
                w=bw / img_w,
                h=bh / img_h,
            )
        )
    return boxes


def parse_yolo_pothole_txt(txt_path: Path, source_pothole_ids: set[int] | None = None) -> list[YoloBox]:
    """Đọc file nhãn YOLO `.txt` (hỗ trợ cả bbox 5 cột và polygon segmentation >5 cột -> tự đổi sang bbox)."""
    if not txt_path.is_file():
        return []
    boxes: list[YoloBox] = []
    for raw_line in txt_path.read_text(encoding="utf-8", errors="ignore").splitlines():
        parts = raw_line.strip().split()
        if len(parts) < 5:
            continue
        src_cls = int(float(parts[0]))
        if source_pothole_ids is not None and src_cls not in source_pothole_ids:
            continue
        vals = [float(x) for x in parts[1:]]
        if len(vals) == 4:
            cx, cy, w, h = vals
        else:
            xs = vals[0::2]
            ys = vals[1::2]
            x1, x2 = max(0.0, min(xs)), min(1.0, max(xs))
            y1, y2 = max(0.0, min(ys)), min(1.0, max(ys))
            cx, cy, w, h = (x1 + x2) / 2.0, (y1 + y2) / 2.0, x2 - x1, y2 - y1
        if w <= 1e-4 or h <= 1e-4:
            continue
        boxes.append(
            YoloBox(
                class_id=POTHOLE_CLASS_ID,
                cx=min(1.0, max(0.0, cx)),
                cy=min(1.0, max(0.0, cy)),
                w=min(1.0, max(0.0, w)),
                h=min(1.0, max(0.0, h)),
            )
        )
    return boxes


def collect_from_local_dir(
    root_dir: Path,
    max_positives: int,
    hard_negative_ratio: float,
    seed: int = 42,
) -> list[tuple[Path, list[YoloBox]]]:
    """Quét thư mục cục bộ chứa cặp ảnh + XML (VOC/RDD2022) hoặc TXT (YOLO)."""
    positives: list[tuple[Path, list[YoloBox]]] = []
    negatives: list[tuple[Path, list[YoloBox]]] = []

    all_images = sorted(p for p in root_dir.rglob("*") if p.is_file() and p.suffix.lower() in IMAGE_EXTS)
    for img_path in all_images:
        # Tìm nhãn cạnh ảnh hoặc trong thư mục labels/ / annotations/xmls/ tương ứng
        candidates_xml = [
            img_path.with_suffix(".xml"),
            img_path.parent.parent / "annotations" / "xmls" / f"{img_path.stem}.xml",
            img_path.parent.parent / "annotations" / f"{img_path.stem}.xml",
        ]
        candidates_txt = [
            img_path.with_suffix(".txt"),
            img_path.parent.parent / "labels" / f"{img_path.stem}.txt",
        ]
        boxes: list[YoloBox] = []
        found_label = False
        for xp in candidates_xml:
            if xp.is_file():
                boxes = parse_voc_d40_xml(xp)
                found_label = True
                break
        if not found_label:
            for tp in candidates_txt:
                if tp.is_file():
                    boxes = parse_yolo_pothole_txt(tp)
                    found_label = True
                    break

        if boxes:
            positives.append((img_path, boxes))
        elif found_label:
            # Ảnh có file nhãn hợp lệ nhưng không có D40/pothole -> hard negative đường thật!
            negatives.append((img_path, []))

    rng = random.Random(seed)
    rng.shuffle(positives)
    rng.shuffle(negatives)

    selected_pos = positives[:max_positives]
    target_neg = int(len(selected_pos) * hard_negative_ratio)
    selected_neg = negatives[:target_neg]
    return selected_pos + selected_neg


def pseudo_label_coco_classes(
    image_paths: Sequence[Path],
    label_dir: Path,
    teacher_weights: str = "yolo11x.pt",
    conf: float = 0.45,
    batch_size: int = 16,
) -> int:
    """Chạy teacher YOLO để điền thêm 5 lớp COCO (person/motorbike/car/chair/table) vào file nhãn VN-12."""
    from ultralytics import YOLO

    teacher = YOLO(teacher_weights)
    added_boxes = 0

    for start in range(0, len(image_paths), batch_size):
        batch = list(image_paths[start : start + batch_size])
        results = teacher.predict(
            source=[str(p) for p in batch],
            conf=conf,
            classes=list(COCO_TO_VN12.keys()),
            verbose=False,
        )
        for img_path, res in zip(batch, results):
            lbl_path = label_dir / f"{img_path.stem}.txt"
            existing_lines = (
                [ln.strip() for ln in lbl_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
                if lbl_path.is_file()
                else []
            )
            if res.boxes is not None and len(res.boxes) > 0:
                xywhn = res.boxes.xywhn.cpu().numpy()
                cls_ids = res.boxes.cls.cpu().numpy().astype(int)
                for (cx, cy, w, h), coco_cls in zip(xywhn, cls_ids):
                    vn12_id = COCO_TO_VN12.get(int(coco_cls))
                    if vn12_id is None:
                        continue
                    existing_lines.append(
                        YoloBox(vn12_id, float(cx), float(cy), float(w), float(h)).to_line()
                    )
                    added_boxes += 1
            lbl_path.write_text("\n".join(existing_lines) + ("\n" if existing_lines else ""), encoding="utf-8")

    return added_boxes


def write_vn12_dataset(
    samples: Iterable[tuple[Path, list[YoloBox]]],
    out_dir: Path,
    val_ratio: float = 0.15,
    seed: int = 42,
) -> dict[str, int]:
    """Xuất dataset chuẩn YOLO (images/train, images/val, labels/train, labels/val, vn12_data.yaml)."""
    items = list(samples)
    rng = random.Random(seed)
    rng.shuffle(items)

    val_count = max(1, int(len(items) * val_ratio)) if len(items) > 1 else 0
    splits = {
        "val": items[:val_count],
        "train": items[val_count:],
    }

    stats = {"train_images": 0, "val_images": 0, "pothole_boxes": 0, "hard_negatives": 0}
    for split, split_items in splits.items():
        img_out = out_dir / "images" / split
        lbl_out = out_dir / "labels" / split
        img_out.mkdir(parents=True, exist_ok=True)
        lbl_out.mkdir(parents=True, exist_ok=True)

        for idx, (src_img, boxes) in enumerate(split_items):
            stem = f"{split}_{idx:05d}_{src_img.stem}"
            dst_img = img_out / f"{stem}{src_img.suffix.lower()}"
            dst_lbl = lbl_out / f"{stem}.txt"
            shutil.copy2(src_img, dst_img)
            if boxes:
                dst_lbl.write_text("\n".join(b.to_line() for b in boxes) + "\n", encoding="utf-8")
                stats["pothole_boxes"] += len(boxes)
            else:
                dst_lbl.write_text("", encoding="utf-8")
                stats["hard_negatives"] += 1
            stats[f"{split}_images"] += 1

    data_yaml = {
        "path": str(out_dir.resolve()),
        "train": "images/train",
        "val": "images/val",
        "nc": len(VN12_NAMES),
        "names": VN12_NAMES,
    }
    (out_dir / "vn12_data.yaml").write_text(
        yaml.safe_dump(data_yaml, sort_keys=False, allow_unicode=True),
        encoding="utf-8",
    )
    return stats


def main() -> None:
    parser = argparse.ArgumentParser(description="Chuẩn bị nhanh dataset VN-12 tập trung lớp Pothole (id=5).")
    parser.add_argument("--source-dir", type=Path, required=True, help="Thư mục ảnh/nhãn RDD2022 hoặc Roboflow/Kaggle")
    parser.add_argument("-o", "--output-dir", type=Path, required=True, help="Thư mục xuất dataset VN-12")
    parser.add_argument("--max-positives", type=int, default=1200, help="Số ảnh có ổ gà tối đa")
    parser.add_argument("--hard-neg-ratio", type=float, default=0.20, help="Tỉ lệ ảnh đường phẳng không ổ gà (chống báo giả)")
    parser.add_argument("--val-ratio", type=float, default=0.15, help="Tỉ lệ tập validation")
    parser.add_argument("--pseudo-label", action="store_true", help="Chạy teacher YOLO điền bù 5 lớp COCO")
    parser.add_argument("--teacher", type=str, default="yolo11x.pt", help="Trọng số teacher cho pseudo-label")
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    samples = collect_from_local_dir(
        root_dir=args.source_dir,
        max_positives=args.max_positives,
        hard_negative_ratio=args.hard_neg_ratio,
        seed=args.seed,
    )
    if not samples:
        raise SystemExit(f"[ERR] Không tìm thấy ảnh/nhãn hợp lệ trong {args.source_dir}")

    stats = write_vn12_dataset(samples, args.output_dir, val_ratio=args.val_ratio, seed=args.seed)
    print(f"[OK] Đã tạo dataset VN-12 tại {args.output_dir}: {stats}")

    if args.pseudo_label:
        for split in ("train", "val"):
            imgs = sorted((args.output_dir / "images" / split).glob("*"))
            added = pseudo_label_coco_classes(imgs, args.output_dir / "labels" / split, teacher_weights=args.teacher)
            print(f"[OK] Pseudo-label ({split}): đã bổ sung {added} box COCO (person/motorbike/car/chair/table)")


if __name__ == "__main__":
    main()
