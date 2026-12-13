"""Gộp nhiều tập dữ liệu mở định dạng YOLO về đúng 12 lớp VN-12 (ai_pipeline/classes.yaml).

Tính năng chính:
  1. Ánh xạ tên nhãn từ nhiều tập nguồn khác nhau qua `class_mapping_rules.yaml`.
  2. Kẹp tọa độ hợp lệ [0..1] và loại box nhiễu có diện tích nhỏ hơn ngưỡng.
  3. Chống trùng lặp ảnh toàn cục bằng SHA-256 hash nội dung file.
  4. Cân bằng số lượng mẫu theo `max_images_per_class` để lớp phổ biến không áp đảo lớp hiếm.
  5. Chia Train/Val theo nhóm nguồn hoặc tiền tố khu vực (Group-Disjoint Split),
     tránh rò rỉ frame liền kề nhau giữa Train và Val.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import random
import shutil
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import yaml

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}


@dataclass(frozen=True)
class YoloBox:
    class_id: int
    cx: float
    cy: float
    w: float
    h: float

    def to_line(self) -> str:
        return f"{self.class_id} {self.cx:.6f} {self.cy:.6f} {self.w:.6f} {self.h:.6f}"


@dataclass(frozen=True)
class SampleRecord:
    source_name: str
    group_key: str
    image_path: Path
    sha256: str
    boxes: tuple[YoloBox, ...]


def normalize_label_name(name: str) -> str:
    return "_".join(name.strip().lower().replace("-", "_").split())


def load_classes_yaml(classes_path: Path) -> dict[int, dict[str, Any]]:
    raw = yaml.safe_load(classes_path.read_text(encoding="utf-8"))
    num_classes = int(raw["num_classes"])
    classes_dict = {int(k): v for k, v in raw["classes"].items()}
    if len(classes_dict) != num_classes or sorted(classes_dict.keys()) != list(range(num_classes)):
        raise ValueError(f"classes.yaml không hợp lệ: cần class_id liên tục 0..{num_classes - 1}")
    return classes_dict


def load_mapping_rules(rules_path: Path) -> dict[str, Any]:
    raw = yaml.safe_load(rules_path.read_text(encoding="utf-8"))
    aliases = {normalize_label_name(k): int(v) for k, v in raw["label_aliases"].items()}
    raw["label_aliases"] = aliases
    return raw


def load_source_names(source_dir: Path) -> dict[int, str]:
    """Đọc danh sách tên lớp gốc từ data.yaml hoặc classes.txt của tập nguồn."""
    for candidate in ("data.yaml", "dataset.yaml"):
        yaml_file = source_dir / candidate
        if yaml_file.exists():
            data = yaml.safe_load(yaml_file.read_text(encoding="utf-8"))
            names = data.get("names")
            if isinstance(names, list):
                return {idx: str(n) for idx, n in enumerate(names)}
            if isinstance(names, dict):
                return {int(k): str(v) for k, v in names.items()}

    classes_txt = source_dir / "classes.txt"
    if classes_txt.exists():
        lines = [ln.strip() for ln in classes_txt.read_text(encoding="utf-8").splitlines() if ln.strip()]
        return {idx: name for idx, name in enumerate(lines)}

    raise FileNotFoundError(
        f"Không tìm thấy data.yaml / dataset.yaml / classes.txt trong thư mục nguồn: {source_dir}"
    )


def remap_label_file(
    label_path: Path,
    source_names: dict[int, str],
    aliases: dict[str, int],
    num_classes: int,
    min_box_area: float,
) -> list[YoloBox]:
    """Đọc file nhãn YOLO gốc, ánh xạ sang 0..11 và lọc box không hợp lệ."""
    if not label_path.exists():
        return []

    remapped: list[YoloBox] = []
    for raw_line in label_path.read_text(encoding="utf-8").splitlines():
        parts = raw_line.strip().split()
        if len(parts) < 5:
            continue
        try:
            src_cls = int(float(parts[0]))
            cx, cy, w, h = (float(parts[1]), float(parts[2]), float(parts[3]), float(parts[4]))
        except ValueError:
            continue

        src_name = source_names.get(src_cls)
        if src_name is None:
            continue
        target_cls = aliases.get(normalize_label_name(src_name))
        if target_cls is None or not (0 <= target_cls < num_classes):
            continue

        # Chuyển về x1, y1, x2, y2 để kẹp gọn trong [0, 1] tránh tràn khung
        x1 = max(0.0, min(1.0, cx - w * 0.5))
        y1 = max(0.0, min(1.0, cy - h * 0.5))
        x2 = max(0.0, min(1.0, cx + w * 0.5))
        y2 = max(0.0, min(1.0, cy + h * 0.5))
        nw = x2 - x1
        nh = y2 - y1
        if nw <= 0.0 or nh <= 0.0 or (nw * nh) < min_box_area:
            continue

        remapped.append(
            YoloBox(
                class_id=target_cls,
                cx=(x1 + x2) * 0.5,
                cy=(y1 + y2) * 0.5,
                w=nw,
                h=nh,
            )
        )
    return remapped


def infer_group_key(source_name: str, image_path: Path) -> str:
    """Rút khóa nhóm chống rò rỉ frame liền kề (hỗ trợ chuẩn `<loc>__<vid>__f00001.jpg`)."""
    stem = image_path.stem
    if "__" in stem:
        parts = stem.split("__")
        return f"{source_name}:{parts[0]}:{parts[1]}" if len(parts) >= 2 else f"{source_name}:{parts[0]}"
    # Fallback theo thư mục cha + 8 ký tự đầu tên file (gom chuỗi frame liên tiếp)
    prefix = stem.rsplit("_", 1)[0] if "_" in stem else stem[:8]
    return f"{source_name}:{image_path.parent.name}:{prefix}"


def file_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def find_label_for_image(image_path: Path, source_root: Path) -> Path:
    """Tìm file .txt tương ứng cho cấu trúc chuẩn YOLO (images/... -> labels/... hoặc cùng thư mục)."""
    rel = image_path.relative_to(source_root)
    parts = list(rel.parts)
    if "images" in parts:
        idx = parts.index("images")
        parts[idx] = "labels"
        candidate = source_root.joinpath(*parts).with_suffix(".txt")
        if candidate.exists():
            return candidate
    sibling = image_path.with_suffix(".txt")
    if sibling.exists():
        return sibling
    return source_root / "labels" / image_path.with_suffix(".txt").name


def scan_source_datasets(
    source_dirs: list[Path],
    classes: dict[int, dict[str, Any]],
    rules: dict[str, Any],
) -> tuple[list[SampleRecord], dict[str, int]]:
    """Quét toàn bộ thư mục nguồn, ánh xạ nhãn và lọc trùng bằng SHA-256."""
    aliases: dict[str, int] = rules["label_aliases"]
    min_area = float(rules.get("min_box_area_norm", 0.0004))
    num_classes = len(classes)

    seen_hashes: set[str] = set()
    records: list[SampleRecord] = []
    stats = {"duplicates_skipped": 0, "empty_after_remap_skipped": 0}

    for src_dir in source_dirs:
        src_names = load_source_names(src_dir)
        img_files = sorted(
            p for p in src_dir.rglob("*") if p.is_file() and p.suffix.lower() in IMAGE_EXTS
        )
        for img_path in img_files:
            label_path = find_label_for_image(img_path, src_dir)
            boxes = remap_label_file(label_path, src_names, aliases, num_classes, min_area)
            if not boxes:
                stats["empty_after_remap_skipped"] += 1
                continue
            digest = file_sha256(img_path)
            if digest in seen_hashes:
                stats["duplicates_skipped"] += 1
                continue
            seen_hashes.add(digest)
            records.append(
                SampleRecord(
                    source_name=src_dir.name,
                    group_key=infer_group_key(src_dir.name, img_path),
                    image_path=img_path,
                    sha256=digest,
                    boxes=tuple(boxes),
                )
            )
    return records, stats


def cap_samples_per_class(
    records: list[SampleRecord],
    max_per_class: int,
    seed: int = 42,
) -> list[SampleRecord]:
    """Ưu tiên giữ các ảnh chứa lớp hiếm trước, sau đó giới hạn mỗi lớp không vượt quá max_per_class ảnh."""
    if max_per_class <= 0:
        return list(records)

    # Đếm tần suất toàn cục để ưu tiên ảnh có lớp hiếm hơn
    global_counts: Counter[int] = Counter()
    for rec in records:
        for cls_id in {b.class_id for b in rec.boxes}:
            global_counts[cls_id] += 1

    rng = random.Random(seed)
    shuffled = list(records)
    rng.shuffle(shuffled)
    shuffled.sort(key=lambda r: min(global_counts[b.class_id] for b in r.boxes))

    kept: list[SampleRecord] = []
    class_image_counts: Counter[int] = Counter()
    for rec in shuffled:
        present = {b.class_id for b in rec.boxes}
        # Giữ ảnh nếu có ít nhất 1 lớp trong ảnh chưa chạm trần max_per_class
        if any(class_image_counts[c] < max_per_class for c in present):
            kept.append(rec)
            for c in present:
                class_image_counts[c] += 1
    return kept


def group_disjoint_split(
    records: list[SampleRecord],
    val_ratio: float = 0.15,
    seed: int = 42,
) -> tuple[list[SampleRecord], list[SampleRecord]]:
    """Chia Train / Val bảo toàn toàn bộ group_key nằm cùng một phía (không rò rỉ frame liền kề)."""
    groups: dict[str, list[SampleRecord]] = defaultdict(list)
    for rec in records:
        groups[rec.group_key].append(rec)

    group_keys = sorted(groups.keys())
    rng = random.Random(seed)
    rng.shuffle(group_keys)

    target_val = max(1, int(round(len(records) * val_ratio))) if len(group_keys) > 1 and val_ratio > 0 else 0
    val_records: list[SampleRecord] = []
    train_records: list[SampleRecord] = []

    for gkey in group_keys:
        bucket = groups[gkey]
        if len(val_records) < target_val and (len(train_records) > 0 or len(group_keys) > 1):
            # Giữ lại ít nhất 1 nhóm cho train
            if len(val_records) + len(bucket) < len(records):
                val_records.extend(bucket)
                continue
        train_records.extend(bucket)

    return train_records, val_records


def merge_datasets(
    source_dirs: list[Path],
    output_dir: Path,
    classes_path: Path,
    rules_path: Path,
    max_per_class_override: int | None = None,
    val_ratio_override: float | None = None,
) -> dict[str, Any]:
    classes = load_classes_yaml(classes_path)
    rules = load_mapping_rules(rules_path)
    max_per_class = (
        max_per_class_override
        if max_per_class_override is not None
        else int(rules.get("max_images_per_class", 1200))
    )
    val_ratio = val_ratio_override if val_ratio_override is not None else float(rules.get("val_ratio", 0.15))
    seed = int(rules.get("random_seed", 42))

    raw_records, scan_stats = scan_source_datasets(source_dirs, classes, rules)
    capped = cap_samples_per_class(raw_records, max_per_class=max_per_class, seed=seed)
    train_recs, val_recs = group_disjoint_split(capped, val_ratio=val_ratio, seed=seed)

    for split_name, split_recs in (("train", train_recs), ("val", val_recs)):
        img_out = output_dir / "images" / split_name
        lbl_out = output_dir / "labels" / split_name
        img_out.mkdir(parents=True, exist_ok=True)
        lbl_out.mkdir(parents=True, exist_ok=True)
        for rec in split_recs:
            unique_stem = f"{rec.source_name}_{rec.image_path.stem}_{rec.sha256[:8]}"
            dst_img = img_out / f"{unique_stem}{rec.image_path.suffix.lower()}"
            dst_lbl = lbl_out / f"{unique_stem}.txt"
            shutil.copy2(rec.image_path, dst_img)
            dst_lbl.write_text("\n".join(b.to_line() for b in rec.boxes) + "\n", encoding="utf-8")

    # Sinh vn12_data.yaml chuẩn Ultralytics
    data_yaml = {
        "path": str(output_dir.resolve()),
        "train": "images/train",
        "val": "images/val",
        "nc": len(classes),
        "names": {cid: meta["name"] for cid, meta in sorted(classes.items())},
    }
    (output_dir / "vn12_data.yaml").write_text(
        yaml.safe_dump(data_yaml, sort_keys=False, allow_unicode=True), encoding="utf-8"
    )

    def count_split(recs: list[SampleRecord]) -> dict[str, dict[str, int]]:
        img_c: Counter[int] = Counter()
        box_c: Counter[int] = Counter()
        for r in recs:
            for cid in {b.class_id for b in r.boxes}:
                img_c[cid] += 1
            for b in r.boxes:
                box_c[b.class_id] += 1
        return {
            classes[cid]["name"]: {"images": img_c[cid], "boxes": box_c[cid]}
            for cid in sorted(classes.keys())
        }

    summary = {
        "sources": [str(s) for s in source_dirs],
        "total_scanned_valid": len(raw_records),
        "total_after_cap": len(capped),
        "train_images": len(train_recs),
        "val_images": len(val_recs),
        "duplicates_skipped": scan_stats["duplicates_skipped"],
        "empty_after_remap_skipped": scan_stats["empty_after_remap_skipped"],
        "train_groups": len({r.group_key for r in train_recs}),
        "val_groups": len({r.group_key for r in val_recs}),
        "overlap_groups": len({r.group_key for r in train_recs} & {r.group_key for r in val_recs}),
        "per_class_train": count_split(train_recs),
        "per_class_val": count_split(val_recs),
    }
    (output_dir / "dataset_summary.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    return summary


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[3]
    parser = argparse.ArgumentParser(description="Gộp & chuẩn hóa nhiều tập YOLO về 12 lớp VN-12.")
    parser.add_argument("--sources", type=Path, nargs="+", required=True, help="Danh sách thư mục dataset nguồn.")
    parser.add_argument("-o", "--output", type=Path, required=True, help="Thư mục xuất dataset VN-12 đã gộp.")
    parser.add_argument("--classes", type=Path, default=repo_root / "ai_pipeline" / "classes.yaml")
    parser.add_argument(
        "--rules", type=Path, default=repo_root / "ai_pipeline" / "detection" / "data" / "class_mapping_rules.yaml"
    )
    parser.add_argument("--max-per-class", type=int, default=None)
    parser.add_argument("--val-ratio", type=float, default=None)
    args = parser.parse_args(argv)

    summary = merge_datasets(
        source_dirs=args.sources,
        output_dir=args.output,
        classes_path=args.classes,
        rules_path=args.rules,
        max_per_class_override=args.max_per_class,
        val_ratio_override=args.val_ratio,
    )
    print(
        f"[OK] Đã gộp xong: train={summary['train_images']}, val={summary['val_images']}, "
        f"trùng bỏ qua={summary['duplicates_skipped']}, rò rỉ nhóm={summary['overlap_groups']}"
    )
    for cls_name, counts in summary["per_class_train"].items():
        flag = " [CẢNH BÁO < 100 ẢNH -> XEM GATE 2]" if counts["images"] < 100 else ""
        print(f"  - {cls_name:22s}: {counts['images']:4d} ảnh / {counts['boxes']:5d} box{flag}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
