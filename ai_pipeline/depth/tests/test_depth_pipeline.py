"""Unit tests for TV2 Depth Calibration, Geometry, Free-Space & 4-Method Ablation."""

import json
import sys
import unittest
from pathlib import Path

import numpy as np

DEPTH_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(DEPTH_DIR / "scripts"))

import fit_affine_and_eval as fae  # noqa: E402


class TestDepthPipeline(unittest.TestCase):
    def test_huber_affine_ignores_outlier(self):
        rng = np.random.default_rng(42)
        d_raw = np.linspace(1.0, 5.0, 20)
        z_true = 1.15 * d_raw - 0.12 + rng.normal(0, 0.01, size=d_raw.shape)
        z_true[5] += 4.5  # Strong outlier
        a, b = fae.fit_huber_affine(d_raw, z_true, delta=0.2)
        self.assertAlmostEqual(a, 1.15, delta=0.05)
        self.assertAlmostEqual(b, -0.12, delta=0.10)

    def test_fusion_test_vectors_consistency(self):
        calib = json.loads((DEPTH_DIR / "data" / "device_calibration.json").read_text(encoding="utf-8"))
        vectors = json.loads((DEPTH_DIR / "data" / "fusion_test_vectors.json").read_text(encoding="utf-8"))
        intr = calib["intrinsics"]
        for v in vectors["vectors"]:
            ab = calib["affine"][v["env"]]
            z_c = ab["a"] * v["d_raw"] + ab["b"]
            fwd, lat, dn, d_horiz = fae.point_from_depth(v["x_norm"], v["y_norm"], z_c, intr, v["pitch_deg"])
            exp = v["expected"]
            self.assertAlmostEqual(z_c, exp["z_c_m"], delta=1e-4)
            self.assertAlmostEqual(fwd, exp["forward_m"], delta=1e-4)
            self.assertAlmostEqual(lat, exp["lateral_m"], delta=1e-4)
            self.assertAlmostEqual(dn, exp["down_m"], delta=1e-4)
            self.assertAlmostEqual(d_horiz, exp["d_horiz_m"], delta=1e-4)

    def test_free_space_corridors_and_hazards(self):
        intr = {"width": 480, "height": 640, "fx": 560.2, "fy": 560.2, "cx": 240.0, "cy": 320.0}
        dmap = np.full((64, 48), 4.0, dtype=np.float32)
        dmap[:, :16] = 1.2  # LEFT blocked close
        dmap[:20, 12:36] = 1.8  # H3 head-level obstacle
        dmap[48:, :] = 2.0  # Flat ground at bottom (~1.2m below camera)
        res = fae.analyze_free_space(dmap, intr, pitch_deg=10.0, h_cam_m=1.25, affine_ab={"a": 1.0, "b": 0.0})
        self.assertIn(res["recommended_dir"], ("CENTER", "RIGHT"))
        self.assertTrue(res["head_hazard_h3"])
        self.assertFalse(res["dropoff_h2"])

    def test_ablation_evaluator_runs(self):
        intr = {"width": 480, "height": 640, "fx": 560.2, "fy": 560.2, "cx": 240.0, "cy": 320.0}
        affine = {"INDOOR": {"a": 1.0, "b": 0.0}, "OUTDOOR": {"a": 1.0, "b": 0.0}}
        rows = [
            {"split": "test", "env": "indoor", "u_px": "240", "v_px": "320", "d_raw_m": "2.0", "d_horiz_m": "1.97", "pitch_deg": "10.0", "h_cam_m": "1.25"},
            {"split": "test", "env": "outdoor", "u_px": "240", "v_px": "320", "d_raw_m": "3.5", "d_horiz_m": "3.45", "pitch_deg": "10.0", "h_cam_m": "1.25"},
        ]
        ablation = fae.evaluate_ablation(rows, intr, affine)
        self.assertIn("INDOOR", ablation)
        self.assertIn("OUTDOOR", ablation)
        self.assertEqual(ablation["INDOOR"]["3_CalibratedDepth"]["n"], 1)


if __name__ == "__main__":
    unittest.main()
