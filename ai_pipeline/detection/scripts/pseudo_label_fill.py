"""Điền bù nhãn khuyết (Partial Annotation Fix) bằng YOLO26x pretrained COCO.

Vấn đề: Các tập đơn lớp như RDD2022 (chỉ vẽ ổ gà) hoặc Staircase (chỉ vẽ cầu thang)
bỏ trống nhãn person/motorbike/car trong ảnh. Nếu train thẳng, YOLO sẽ học nhầm
người/xe máy là nền làm tụt Recall.

Cách xử lý an toàn (non-destructive):
  - Chỉ bổ sung các lớp COCO nằm trong `coco_pseudo_fill_map` (person, motorbike, car, chair, table).
  - Chỉ giữ box dự đoán có `confidence >= conf_thresh` (mặc định 0.45).
  - Chỉ thêm nếu `IoU` với MỌI box ground-truth hiện có `< iou_thresh` (mặc định 0.30).
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path

import yaml

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}


@dataclass(frozen=True)
class BoxNorm:
    class_id: int
    cx: float
    cy: float
    w: float
    h: float
    confidence: float = 1.0

    def to_xyxy(self) -> tuple[float, float, float, float]:
        return (
            max(0.0, self.cx - self.w * 0.5),
            max(0.0, self.cy - self.h * 0.5),
            min(1.0, self.cx + self.w * 0.5),
            min(1.0, self.cy + self.h * 0.5),
        )

    def to_yolo_line(self) -> str:
        return f"{self.class_id} {self.cx:.6f} {self.cy:.6f} {self.w:.6f} {self.h:.6f}"


def compute_iou(a: BoxNorm, b: BoxNorm) -> float:
    ax1, ay1, ax2, ay2 = a.to_xyxy()
    bx1, by1, bx2, by2 = b.to_xyxy()
    ix1, iy1 = max(ax1, bx1), max(ay1, by1)
    ix2, iy2 = min(ax2, bx2), min(ay2, by2)
    inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
    if inter <= 0.0:
        return 0.0
    area_a = max(0.0, ax2 - ax1) * max(0.0, ay2 - ay1)
    area_b = max(0.0, bx2 - bx1) * max(0.0, by2 - by1)
    union = area_a + area_b - inter
    return inter / union if union > 0.0 else 0.0


def merge_pseudo_boxes(
    existing_gt: list[BoxNorm],
    candidates: list[BoxNorm],
    conf_thresh: float = 0.45,
    iou_thresh: float = 0.30,
) -> tuple[list[BoxNorm], int]:
    """Hợp nhất nhãn ground-truth với ứng viên pseudo-label mà không ghi đè GT."""
    merged = list(existing_gt)
    added = 0
    for cand in sorted(candidates, key=lambda b: b.confidence, reverse=True):
        if cand.confidence < conf_thresh:
            continue
        if any(compute_iou(cand, existing) >= iou_thresh for existing in merged):
            continue
        merged.append(cand)
        added += 1
    return merged, added


def read_yolo_labels(label_path: Path) -> list[BoxNorm]:
    if not label_path.exists():
        return []
    boxes: list[BoxNorm] = []
    for ln in label_path.read_text(encoding="utf-8").splitlines():
        parts = ln.strip().split()
        if len(parts) < 5:
            continue
        boxes.append(
            BoxNorm(
                class_id=int(float(parts[0])),
                cx=float(parts[1]),
                cy=float(parts[2]),
                w=float(parts[3]),
                h=float(parts[4]),
            )
        )
    return boxes


def run_pseudo_fill(
    images_dir: Path,
    labels_dir: Path,
    rules_path: Path,
    teacher_model: str = "yolo26x.pt",
    conf_thresh: float = 0.45,
    iou_thresh: float = 0.30,
    imgsz: int = 640,
    dry_run: bool = False,
) -> dict[str, int]:
    from ultralytics import YOLO

    rules = yaml.safe_load(rules_path.read_text(encoding="utf-8"))
    coco_map = {int(k): int(v) for k, v in rules["coco_pseudo_fill_map"].items()}
    allowed_coco = sorted(coco_map.keys())

    model = YOLO(teacher_model)
    image_paths = sorted(p for p in images_dir.rglob("*") if p.is_file() and p.suffix.lower() in IMAGE_EXTS)

    total_images = 0
    modified_images = 0
    total_added = 0

    for img_path in image_paths:
        total_images += 1
        rel = img_path.relative_to(images_dir)
        lbl_path = (labels_dir / rel).with_suffix(".txt")
        existing = read_yolo_labels(lbl_path)

        result = model.predict(
            source=str(img_path),
            imgsz=imgsz,
            conf=conf_thresh,
            classes=allowed_coco,
            verbose=False,
        )[0]

        candidates: list[BoxNorm] = []
        if result.boxes is not None and len(result.boxes) > 0:
            xywhn = result.boxes.xywhn.cpu().numpy()
            confs = result.boxes.conf.cpu().numpy()
            clss = result.boxes.cls.cpu().numpy().astype(int)
            for (cx, cy, w, h), conf, coco_cls in zip(xywhn, confs, clss):
                target_cls = coco_map.get(int(coco_cls))
                if target_cls is None:
                    continue
                candidates.append(
                    BoxNorm(
                        class_id=target_cls,
                        cx=float(cx),
                        cy=float(cy),
                        w=float(w),
                        h=float(h),
                        confidence=float(conf),
                    )
                )

        merged, added = merge_pseudo_boxes(existing, candidates, conf_thresh=conf_thresh, iou_thresh=iou_thresh)
        if added > 0:
            modified_images += 1
            total_added += added
            if not dry_run:
                lbl_path.parent.mkdir(parents=True, exist_ok=True)
                lbl_path.write_text("\n".join(b.to_yolo_line() for b in merged) + "\n", encoding="utf-8")

    return {
        "total_images": total_images,
        "modified_images": modified_images,
        "total_boxes_added": total_added,
    }


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[3]
    parser = argparse.ArgumentParser(description="Điền bù nhãn COCO khuyết trên các tập đơn lớp bằng YOLO26x.")
    parser.add_argument("--images", type=Path, required=True, help="Thư mục ảnh (VD: merged/images/train).")
    parser.add_argument("--labels", type=Path, required=True, help="Thư mục nhãn YOLO (VD: merged/labels/train).")
    parser.add_argument(
        "--rules", type=Path, default=repo_root / "ai_pipeline" / "detection" / "data" / "class_mapping_rules.yaml"
    )
    parser.add_argument("--teacher", type=str, default="yolo26x.pt", help="Model giáo viên (mặc định: yolo26x.pt).")
    parser.add_argument("--conf", type=float, default=0.45, help="Ngưỡng tin cậy tối thiểu để điền bù.")
    parser.add_argument("--iou", type=float, default=0.30, help="Ngưỡng IoU chống đè nhãn ground-truth.")
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--dry-run", action="store_true", help="Chỉ thống kê, không ghi đè file nhãn.")
    args = parser.parse_args(argv)

    report = run_pseudo_fill(
        images_dir=args.images,
        labels_dir=args.labels,
        rules_path=args.rules,
        teacher_model=args.teacher,
        conf_thresh=args.conf,
        iou_thresh=args.iou,
        imgsz=args.imgsz,
        dry_run=args.dry_run,
    )
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
