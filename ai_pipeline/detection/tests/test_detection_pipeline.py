"""Bộ Unit Test tự động cho toàn bộ pipeline TV1 (ai_pipeline/classes.yaml & ai_pipeline/detection/).

Chạy từ thư mục gốc repo:
    python -m unittest discover -s ai_pipeline/detection/tests -v
"""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

import cv2
import numpy as np
import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
SCRIPTS_DIR = REPO_ROOT / "ai_pipeline" / "detection" / "scripts"
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import evaluate_tiers
import export_and_verify
import extract_frames
import merge_and_remap
import pseudo_label_fill


class TestClassesAndContractsAlignment(unittest.TestCase):
    def test_classes_yaml_matches_spatial_and_alert_contracts(self) -> None:
        classes_yaml = REPO_ROOT / "ai_pipeline" / "classes.yaml"
        spatial_schema = json.loads(
            (REPO_ROOT / "contracts" / "spatial_object.schema.json").read_text(encoding="utf-8")
        )
        alert_schema = json.loads(
            (REPO_ROOT / "contracts" / "hazard_alert.schema.json").read_text(encoding="utf-8")
        )

        classes = merge_and_remap.load_classes_yaml(classes_yaml)
        self.assertEqual(len(classes), 12)
        self.assertEqual(max(classes.keys()), spatial_schema["properties"]["class_id"]["maximum"])

        valid_clips = set(alert_schema["properties"]["audio_clip"]["enum"])
        for cid, meta in classes.items():
            self.assertIn(meta["tier"], {1, 2, 3}, f"Tier sai ở class {cid}")
            self.assertIn(meta["audio_clip"], valid_clips, f"audio_clip không hợp lệ ở class {cid}")
            self.assertGreater(float(meta["risk_weight"]), 0.0)

    def test_classes_android_json_in_sync_with_yaml(self) -> None:
        classes_yaml = REPO_ROOT / "ai_pipeline" / "classes.yaml"
        android_json = REPO_ROOT / "ai_pipeline" / "detection" / "specs" / "classes_android.json"
        expected = export_and_verify.build_classes_android_payload(classes_yaml)
        actual = json.loads(android_json.read_text(encoding="utf-8"))
        self.assertEqual(actual, expected)

    def test_specs_and_notebooks_are_valid_json(self) -> None:
        coco_spec = REPO_ROOT / "ai_pipeline" / "detection" / "specs" / "detector_coco6_spec.json"
        spec_data = json.loads(coco_spec.read_text(encoding="utf-8"))
        self.assertEqual(spec_data["variants"]["512"]["input_shape"], [1, 3, 512, 512])
        self.assertEqual(spec_data["variants"]["512"]["output_shape"], [1, 84, 5376])

        nb_dir = REPO_ROOT / "ai_pipeline" / "detection" / "notebooks"
        for nb_file in sorted(nb_dir.glob("*.ipynb")):
            nb = json.loads(nb_file.read_text(encoding="utf-8"))
            self.assertGreaterEqual(len(nb.get("cells", [])), 3, f"Notebook {nb_file.name} quá ít cell")


class TestMergeAndRemap(unittest.TestCase):
    def test_merge_remaps_deduplicates_and_splits_disjoint_groups(self) -> None:
        classes_yaml = REPO_ROOT / "ai_pipeline" / "classes.yaml"
        rules_yaml = REPO_ROOT / "ai_pipeline" / "detection" / "data" / "class_mapping_rules.yaml"

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src_a = root / "src_rdd"
            src_b = root / "src_coco"
            for d in (src_a, src_b):
                (d / "images").mkdir(parents=True)
                (d / "labels").mkdir(parents=True)

            (src_a / "data.yaml").write_text("names: ['D40', 'unknown_junk']\n", encoding="utf-8")
            (src_b / "data.yaml").write_text("names: ['motorcycle', 'dining table']\n", encoding="utf-8")

            # Tạo 4 ảnh khác nhau ở 4 nhóm khu vực riêng + 1 ảnh trùng nội dung SHA-256
            img1 = np.full((64, 64, 3), 10, dtype=np.uint8)
            img2 = np.full((64, 64, 3), 80, dtype=np.uint8)
            img3 = np.full((64, 64, 3), 150, dtype=np.uint8)
            img4 = np.full((64, 64, 3), 220, dtype=np.uint8)

            cv2.imwrite(str(src_a / "images" / "khuA__v1__f000001.jpg"), img1)
            (src_a / "labels" / "khuA__v1__f000001.txt").write_text(
                "0 0.5 0.5 0.3 0.3\n1 0.2 0.2 0.2 0.2\n0 0.1 0.1 0.005 0.005\n", encoding="utf-8"
            )
            # Ảnh trùng nội dung img1 -> phải bị loại
            cv2.imwrite(str(src_a / "images" / "khuA__v2__f000002.jpg"), img1)
            (src_a / "labels" / "khuA__v2__f000002.txt").write_text("0 0.5 0.5 0.3 0.3\n", encoding="utf-8")

            cv2.imwrite(str(src_a / "images" / "khuB__v1__f000001.jpg"), img2)
            (src_a / "labels" / "khuB__v1__f000001.txt").write_text("0 0.98 0.5 0.2 0.2\n", encoding="utf-8")

            cv2.imwrite(str(src_b / "images" / "khuC__v1__f000001.jpg"), img3)
            (src_b / "labels" / "khuC__v1__f000001.txt").write_text("0 0.5 0.5 0.4 0.4\n", encoding="utf-8")

            cv2.imwrite(str(src_b / "images" / "khuD__v1__f000001.jpg"), img4)
            (src_b / "labels" / "khuD__v1__f000001.txt").write_text("1 0.5 0.5 0.4 0.4\n", encoding="utf-8")

            out_dir = root / "merged"
            summary = merge_and_remap.merge_datasets(
                source_dirs=[src_a, src_b],
                output_dir=out_dir,
                classes_path=classes_yaml,
                rules_path=rules_yaml,
                max_per_class_override=100,
                val_ratio_override=0.25,
            )

            self.assertEqual(summary["duplicates_skipped"], 1)
            self.assertEqual(summary["overlap_groups"], 0)
            self.assertEqual(summary["train_images"] + summary["val_images"], 4)
            self.assertTrue((out_dir / "vn12_data.yaml").exists())

            # Kiểm tra nhãn đã remap đúng: D40 -> 5 (pothole), motorcycle -> 1, dining table -> 11
            all_cls_ids = set()
            for lbl in (out_dir / "labels").rglob("*.txt"):
                for ln in lbl.read_text(encoding="utf-8").splitlines():
                    parts = ln.split()
                    cid = int(parts[0])
                    cx, cy, w, h = map(float, parts[1:5])
                    all_cls_ids.add(cid)
                    self.assertGreaterEqual(cx - w * 0.5, -1e-5)
                    self.assertLessEqual(cx + w * 0.5, 1.0 + 1e-5)
            self.assertEqual(all_cls_ids, {1, 5, 11})


class TestPseudoLabelFill(unittest.TestCase):
    def test_non_destructive_merge_respects_iou_and_conf(self) -> None:
        gt = [pseudo_label_fill.BoxNorm(class_id=5, cx=0.5, cy=0.7, w=0.2, h=0.2)]  # pothole
        candidates = [
            # Trùng vị trí GT (IoU cao) -> phải bỏ qua
            pseudo_label_fill.BoxNorm(class_id=1, cx=0.51, cy=0.71, w=0.2, h=0.2, confidence=0.90),
            # Khác vị trí, conf cao -> phải thêm
            pseudo_label_fill.BoxNorm(class_id=0, cx=0.2, cy=0.3, w=0.15, h=0.3, confidence=0.82),
            # Conf thấp (< 0.45) -> phải bỏ qua
            pseudo_label_fill.BoxNorm(class_id=2, cx=0.8, cy=0.3, w=0.2, h=0.2, confidence=0.30),
        ]
        merged, added = pseudo_label_fill.merge_pseudo_boxes(gt, candidates, conf_thresh=0.45, iou_thresh=0.30)
        self.assertEqual(added, 1)
        self.assertEqual(len(merged), 2)
        self.assertEqual([b.class_id for b in merged], [5, 0])


class TestEvaluateTiers(unittest.TestCase):
    def test_tiered_ap50_and_recall_computation(self) -> None:
        classes_yaml = REPO_ROOT / "ai_pipeline" / "classes.yaml"
        gts = [
            evaluate_tiers.DetBox("img1", 0, 0.1, 0.1, 0.4, 0.6),  # person (Tier 1)
            evaluate_tiers.DetBox("img1", 5, 0.5, 0.7, 0.7, 0.9),  # pothole (Tier 3)
            evaluate_tiers.DetBox("img2", 5, 0.2, 0.6, 0.4, 0.8),  # pothole (Tier 3) -> bị sót
        ]
        preds = [
            evaluate_tiers.DetBox("img1", 0, 0.1, 0.1, 0.4, 0.6, confidence=0.95),
            evaluate_tiers.DetBox("img1", 5, 0.5, 0.7, 0.7, 0.9, confidence=0.80),
        ]
        res = evaluate_tiers.evaluate_predictions(gts, preds, classes_yaml, iou_thresh=0.5, recall_conf_thresh=0.3)
        self.assertAlmostEqual(res["per_class"]["person"]["ap50"], 1.0, places=4)
        self.assertAlmostEqual(res["per_class"]["person"]["recall"], 1.0, places=4)
        self.assertAlmostEqual(res["per_class"]["pothole"]["ap50"], 0.5, places=4)
        self.assertAlmostEqual(res["per_class"]["pothole"]["recall"], 0.5, places=4)
        self.assertAlmostEqual(res["per_tier"]["tier_1"]["map50"], 1.0, places=4)
        self.assertAlmostEqual(res["per_tier"]["tier_3"]["map50"], 0.5, places=4)

        md = evaluate_tiers.format_comparison_markdown(coco_metrics=res, vn12_metrics=res)
        self.assertIn("TIER_1", md)
        self.assertIn("pothole", md)


class TestExtractFrames(unittest.TestCase):
    def test_extract_video_frames_stride_and_location_prefix(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            vid_path = root / "walk01.mp4"
            out_dir = root / "frames"

            fourcc = cv2.VideoWriter_fourcc(*"mp4v")
            writer = cv2.VideoWriter(str(vid_path), fourcc, 10.0, (64, 96))
            for i in range(25):  # 2.5 giây ở 10 FPS -> stride 10 -> 3 khung (0, 10, 20)
                frame = np.full((96, 64, 3), i * 8, dtype=np.uint8)
                writer.write(frame)
            writer.release()

            saved = extract_frames.extract_video_frames(vid_path, out_dir, location="Khu A", target_fps=1.0)
            self.assertEqual(saved, 3)
            files = sorted(p.name for p in out_dir.glob("*.jpg"))
            self.assertTrue(all(f.startswith("khu_a__walk01__f") for f in files))


if __name__ == "__main__":
    unittest.main()
