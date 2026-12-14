"""Đánh giá mAP@0.5 và Recall theo 3 Tier trên tập Mini-Test Thái Nguyên (COCO-6 vs VN-12).

Hỗ trợ 2 chế độ:
  1. Đánh giá trực tiếp từ model `.pt` / `.tflite` của Ultralytics trên thư mục Mini-Test.
  2. Tính toán thuần từ thư mục nhãn ground-truth và dự đoán YOLO (dùng cho kiểm thử tự động).
"""

from __future__ import annotations

import argparse
import json
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np
import yaml

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}


@dataclass(frozen=True)
class DetBox:
    image_id: str
    class_id: int
    x1: float
    y1: float
    x2: float
    y2: float
    confidence: float = 1.0


def box_iou(a: DetBox, b: DetBox) -> float:
    ix1, iy1 = max(a.x1, b.x1), max(a.y1, b.y1)
    ix2, iy2 = min(a.x2, b.x2), min(a.y2, b.y2)
    inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
    if inter <= 0.0:
        return 0.0
    area_a = max(0.0, a.x2 - a.x1) * max(0.0, a.y2 - a.y1)
    area_b = max(0.0, b.x2 - b.x1) * max(0.0, b.y2 - b.y1)
    union = area_a + area_b - inter
    return inter / union if union > 0.0 else 0.0


def compute_ap50_and_recall(
    gts: list[DetBox],
    preds: list[DetBox],
    iou_thresh: float = 0.50,
    recall_conf_thresh: float = 0.30,
) -> tuple[float | None, float | None, int]:
    """Tính AP@0.5 (all-point interpolation) và Recall tại recall_conf_thresh cho 1 lớp."""
    num_gt = len(gts)
    if num_gt == 0:
        return None, None, 0

    gt_by_img: dict[str, list[DetBox]] = defaultdict(list)
    for g in gts:
        gt_by_img[g.image_id].append(g)
    matched: dict[str, list[bool]] = {img: [False] * len(lst) for img, lst in gt_by_img.items()}

    sorted_preds = sorted(preds, key=lambda p: p.confidence, reverse=True)
    tp = np.zeros(len(sorted_preds), dtype=np.float64)
    fp = np.zeros(len(sorted_preds), dtype=np.float64)
    tp_at_conf = 0

    for idx, pred in enumerate(sorted_preds):
        img_gts = gt_by_img.get(pred.image_id, [])
        best_iou = 0.0
        best_j = -1
        for j, gt in enumerate(img_gts):
            if matched[pred.image_id][j]:
                continue
            iou = box_iou(pred, gt)
            if iou > best_iou:
                best_iou = iou
                best_j = j
        if best_iou >= iou_thresh and best_j >= 0:
            matched[pred.image_id][best_j] = True
            tp[idx] = 1.0
            if pred.confidence >= recall_conf_thresh:
                tp_at_conf += 1
        else:
            fp[idx] = 1.0

    recall_at_conf = tp_at_conf / float(num_gt)
    if len(sorted_preds) == 0:
        return 0.0, 0.0, num_gt

    cum_tp = np.cumsum(tp)
    cum_fp = np.cumsum(fp)
    recalls = cum_tp / float(num_gt)
    precisions = cum_tp / np.maximum(cum_tp + cum_fp, 1e-12)

    # All-point precision envelope (chuẩn VOC2010 / COCO)
    mrec = np.concatenate(([0.0], recalls, [1.0]))
    mpre = np.concatenate(([1.0], precisions, [0.0]))
    for i in range(len(mpre) - 2, -1, -1):
        mpre[i] = max(mpre[i], mpre[i + 1])
    change_idx = np.where(mrec[1:] != mrec[:-1])[0]
    ap = float(np.sum((mrec[change_idx + 1] - mrec[change_idx]) * mpre[change_idx + 1]))
    return ap, recall_at_conf, num_gt


def evaluate_predictions(
    gt_boxes: list[DetBox],
    pred_boxes: list[DetBox],
    classes_yaml_path: Path,
    iou_thresh: float = 0.50,
    recall_conf_thresh: float = 0.30,
) -> dict[str, Any]:
    raw = yaml.safe_load(classes_yaml_path.read_text(encoding="utf-8"))
    classes = {int(k): v for k, v in raw["classes"].items()}
    tiers_meta = {int(k): v for k, v in raw["tiers"].items()}

    gt_by_cls: dict[int, list[DetBox]] = defaultdict(list)
    pred_by_cls: dict[int, list[DetBox]] = defaultdict(list)
    for g in gt_boxes:
        gt_by_cls[g.class_id].append(g)
    for p in pred_boxes:
        pred_by_cls[p.class_id].append(p)

    per_class: dict[str, Any] = {}
    tier_aps: dict[int, list[float]] = defaultdict(list)
    tier_recs: dict[int, list[float]] = defaultdict(list)

    for cid, meta in sorted(classes.items()):
        ap, rec, num_gt = compute_ap50_and_recall(
            gt_by_cls[cid],
            pred_by_cls[cid],
            iou_thresh=iou_thresh,
            recall_conf_thresh=recall_conf_thresh,
        )
        per_class[meta["name"]] = {
            "class_id": cid,
            "tier": int(meta["tier"]),
            "gt_count": num_gt,
            "ap50": None if ap is None else round(ap, 4),
            "recall": None if rec is None else round(rec, 4),
        }
        if ap is not None and rec is not None:
            tier_aps[int(meta["tier"])].append(ap)
            tier_recs[int(meta["tier"])].append(rec)

    per_tier: dict[str, Any] = {}
    all_aps: list[float] = []
    all_recs: list[float] = []
    for tid, tmeta in sorted(tiers_meta.items()):
        aps = tier_aps[tid]
        recs = tier_recs[tid]
        all_aps.extend(aps)
        all_recs.extend(recs)
        per_tier[f"tier_{tid}"] = {
            "name": tmeta["name"],
            "target_map50": tmeta["target_map50"],
            "target_recall": tmeta["target_recall"],
            "map50": round(float(np.mean(aps)), 4) if aps else None,
            "recall": round(float(np.mean(recs)), 4) if recs else None,
            "evaluated_classes": len(aps),
        }

    return {
        "overall_map50": round(float(np.mean(all_aps)), 4) if all_aps else None,
        "overall_recall": round(float(np.mean(all_recs)), 4) if all_recs else None,
        "per_tier": per_tier,
        "per_class": per_class,
    }


def load_yolo_gt_folder(images_dir: Path, labels_dir: Path) -> tuple[list[Path], list[DetBox]]:
    images = sorted(p for p in images_dir.rglob("*") if p.is_file() and p.suffix.lower() in IMAGE_EXTS)
    gts: list[DetBox] = []
    for img in images:
        rel = img.relative_to(images_dir)
        lbl = (labels_dir / rel).with_suffix(".txt")
        if not lbl.exists():
            continue
        for ln in lbl.read_text(encoding="utf-8").splitlines():
            parts = ln.strip().split()
            if len(parts) < 5:
                continue
            cid = int(float(parts[0]))
            cx, cy, w, h = (float(parts[1]), float(parts[2]), float(parts[3]), float(parts[4]))
            gts.append(DetBox(img.stem, cid, cx - w * 0.5, cy - h * 0.5, cx + w * 0.5, cy + h * 0.5, 1.0))
    return images, gts


def predict_with_ultralytics(
    model_path: Path,
    images: list[Path],
    imgsz: int,
    coco_to_vn12: dict[int, int] | None = None,
) -> list[DetBox]:
    from ultralytics import YOLO

    model = YOLO(str(model_path), task="detect")
    preds: list[DetBox] = []
    for img in images:
        res = model.predict(source=str(img), imgsz=imgsz, conf=0.05, verbose=False)[0]
        if res.boxes is None or len(res.boxes) == 0:
            continue
        xyxyn = res.boxes.xyxyn.cpu().numpy()
        confs = res.boxes.conf.cpu().numpy()
        clss = res.boxes.cls.cpu().numpy().astype(int)
        for (x1, y1, x2, y2), conf, cid in zip(xyxyn, confs, clss):
            mapped = coco_to_vn12.get(int(cid)) if coco_to_vn12 is not None else int(cid)
            if mapped is None:
                continue
            preds.append(DetBox(img.stem, mapped, float(x1), float(y1), float(x2), float(y2), float(conf)))
    return preds


def format_comparison_markdown(coco_metrics: dict[str, Any] | None, vn12_metrics: dict[str, Any]) -> str:
    def fmt(v: float | None) -> str:
        return "—" if v is None else f"{v * 100:.1f}%"

    lines = [
        "# Báo cáo Đánh giá Mini-Test Thái Nguyên (COCO-6 vs VN-12)",
        "",
        "## 1. Tổng hợp theo Tier",
        "",
        "| Tier | Mục tiêu (mAP@0.5 / Recall) | COCO-6 Baseline | VN-12 Fine-tuned |",
        "|---|:---:|:---:|:---:|",
    ]
    for tier_key, tdata in vn12_metrics["per_tier"].items():
        ct = coco_metrics["per_tier"][tier_key] if coco_metrics else None
        coco_str = f"{fmt(ct['map50'])} / {fmt(ct['recall'])}" if ct else "—"
        vn_str = f"{fmt(tdata['map50'])} / {fmt(tdata['recall'])}"
        target_str = f"≥ {tdata['target_map50']*100:.0f}% / ≥ {tdata['target_recall']*100:.0f}%"
        lines.append(f"| **{tier_key.upper()}** ({tdata['name']}) | {target_str} | {coco_str} | **{vn_str}** |")

    lines += [
        "",
        "## 2. Chi tiết 12 Lớp",
        "",
        "| `id` | Lớp | Tier | Số box GT | COCO-6 (AP50 / Rec) | VN-12 (AP50 / Rec) |",
        "|---:|---|:---:|---:|:---:|:---:|",
    ]
    for cls_name, vdata in vn12_metrics["per_class"].items():
        cdata = coco_metrics["per_class"][cls_name] if coco_metrics else None
        coco_str = f"{fmt(cdata['ap50'])} / {fmt(cdata['recall'])}" if cdata else "—"
        vn_str = f"{fmt(vdata['ap50'])} / {fmt(vdata['recall'])}"
        lines.append(
            f"| {vdata['class_id']} | `{cls_name}` | {vdata['tier']} | {vdata['gt_count']} | {coco_str} | {vn_str} |"
        )
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[3]
    parser = argparse.ArgumentParser(description="Chấm điểm mAP@0.5 & Recall theo Tier trên Mini-Test Thái Nguyên.")
    parser.add_argument("--images", type=Path, required=True, help="Thư mục ảnh Mini-Test (đã Auto-Blur).")
    parser.add_argument("--labels", type=Path, required=True, help="Thư mục nhãn YOLO ground-truth của Mini-Test.")
    parser.add_argument("--vn12-model", type=Path, required=True, help="Đường dẫn model VN-12 (.pt hoặc .tflite).")
    parser.add_argument("--coco-model", type=Path, default=None, help="Đường dẫn model COCO baseline (tùy chọn).")
    parser.add_argument("--classes", type=Path, default=repo_root / "ai_pipeline" / "classes.yaml")
    parser.add_argument("--imgsz", type=int, default=512)
    parser.add_argument("--conf", type=float, default=0.30, help="Ngưỡng conf tính Recall triển khai.")
    parser.add_argument("-o", "--output-dir", type=Path, required=True)
    args = parser.parse_args(argv)

    images, gts = load_yolo_gt_folder(args.images, args.labels)
    raw_cls = yaml.safe_load(args.classes.read_text(encoding="utf-8"))
    coco_to_vn12 = {
        int(meta["coco_id"]): int(cid)
        for cid, meta in raw_cls["classes"].items()
        if meta.get("coco_id") is not None
    }

    vn12_preds = predict_with_ultralytics(args.vn12_model, images, imgsz=args.imgsz, coco_to_vn12=None)
    vn12_metrics = evaluate_predictions(gts, vn12_preds, args.classes, recall_conf_thresh=args.conf)

    coco_metrics = None
    if args.coco_model is not None:
        coco_preds = predict_with_ultralytics(args.coco_model, images, imgsz=args.imgsz, coco_to_vn12=coco_to_vn12)
        coco_metrics = evaluate_predictions(gts, coco_preds, args.classes, recall_conf_thresh=args.conf)

    args.output_dir.mkdir(parents=True, exist_ok=True)
    (args.output_dir / "eval_metrics.json").write_text(
        json.dumps({"coco_baseline": coco_metrics, "vn12_finetuned": vn12_metrics}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    report_md = format_comparison_markdown(coco_metrics, vn12_metrics)
    (args.output_dir / "eval_report.md").write_text(report_md, encoding="utf-8")
    print(report_md)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
