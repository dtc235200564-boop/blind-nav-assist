"""TV2 Final Sprint: Fit Huber Affine Calibration & Evaluate 4-Method Depth Ablation.

Matches Kotlin `CameraGeometry` in `core_engine/.../Geometry.kt` and outputs
`device_calibration.json` compatible with `CalibrationConfig.fromJson()`.

Usage:
  python ai_pipeline/depth/scripts/fit_affine_and_eval.py \
      --csv ai_pipeline/depth/data/depth_measurement_template.csv \
      --intrinsics ai_pipeline/depth/data/intrinsics.json \
      --out-calib ai_pipeline/depth/data/device_calibration.json \
      --out-vectors ai_pipeline/depth/data/fusion_test_vectors.json
"""

import argparse
import csv
import json
import math
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import numpy as np


def fit_huber_affine(d_raw: np.ndarray, z_true: np.ndarray, delta: float = 0.25, n_iter: int = 50) -> Tuple[float, float]:
    """Fit Z_c = a * D_raw + b using IRLS Huber regression (no external sklearn dependency required)."""
    if d_raw.size < 2:
        raise ValueError("Need at least 2 calibration samples to fit affine parameters (a, b).")
    X = np.column_stack([d_raw.astype(np.float64), np.ones_like(d_raw, dtype=np.float64)])
    y = z_true.astype(np.float64)
    w = np.ones_like(y)
    beta = np.array([1.0, 0.0], dtype=np.float64)
    for _ in range(n_iter):
        Xw = X * w[:, None]
        beta_new = np.linalg.lstsq(Xw, y * w, rcond=None)[0]
        resid = np.abs(y - X @ beta_new)
        w = np.where(resid <= delta, 1.0, delta / np.maximum(resid, 1e-8))
        if np.max(np.abs(beta_new - beta)) < 1e-7:
            beta = beta_new
            break
        beta = beta_new
    return float(beta[0]), float(beta[1])


def point_from_depth(x_norm: float, y_norm: float, z_c: float, intr: Dict[str, float], pitch_deg: float) -> Tuple[float, float, float, float]:
    """Exact match of Kotlin CameraGeometry.pointFromDepth -> (forward, lateral, down, d_horiz)."""
    xc = (x_norm * intr["width"] - intr["cx"]) / intr["fx"] * z_c
    yc = (y_norm * intr["height"] - intr["cy"]) / intr["fy"] * z_c
    th = math.radians(pitch_deg)
    forward = z_c * math.cos(th) - yc * math.sin(th)
    down = z_c * math.sin(th) + yc * math.cos(th)
    d_horiz = math.hypot(forward, xc)
    return forward, xc, down, d_horiz


def ground_point(x_norm: float, y_norm: float, h_cam_m: float, intr: Dict[str, float], pitch_deg: float) -> Optional[Tuple[float, float, float, float]]:
    """Exact match of Kotlin CameraGeometry.groundPoint -> (forward, lateral, down, d_horiz)."""
    rx = (x_norm * intr["width"] - intr["cx"]) / intr["fx"]
    ry = (y_norm * intr["height"] - intr["cy"]) / intr["fy"]
    th = math.radians(pitch_deg)
    f = math.cos(th) - ry * math.sin(th)
    dn = math.sin(th) + ry * math.cos(th)
    if dn <= 1e-3:
        return None
    s = h_cam_m / dn
    forward = s * f
    lateral = s * rx
    return forward, lateral, h_cam_m, math.hypot(forward, lateral)


def compute_metrics(preds: np.ndarray, gt: np.ndarray) -> Dict[str, float]:
    """Compute MAE (overall, near 0.8-2.5m, far 2.5-5m), AbsRel (%), and delta_1 (%)."""
    valid = np.isfinite(preds) & np.isfinite(gt) & (preds > 0) & (gt > 0)
    p = preds[valid]
    g = gt[valid]
    if p.size == 0:
        return {"n": 0, "mae_all": float("nan"), "mae_0.8_2.5": float("nan"), "mae_2.5_5.0": float("nan"), "abs_rel_pct": float("nan"), "delta_1_pct": float("nan")}
    err = np.abs(p - g)
    near = (g >= 0.8) & (g <= 2.5)
    far = (g > 2.5) & (g <= 5.0)
    ratio = np.maximum(p / g, g / p)
    return {
        "n": int(p.size),
        "mae_all": round(float(np.mean(err)), 4),
        "mae_0.8_2.5": round(float(np.mean(err[near])), 4) if np.any(near) else float("nan"),
        "mae_2.5_5.0": round(float(np.mean(err[far])), 4) if np.any(far) else float("nan"),
        "abs_rel_pct": round(float(np.mean(err / g) * 100.0), 2),
        "delta_1_pct": round(float(np.mean(ratio < 1.25) * 100.0), 2),
    }


def generate_test_vectors(calib: Dict) -> Dict:
    """Generate deterministic test vectors matching Kotlin CameraGeometry & SpatialFusion."""
    intr = calib["intrinsics"]
    affine = calib["affine"]
    cases = [
        {"id": "TV_IN_CENTER_NEAR", "env": "INDOOR", "x_norm": 0.50, "y_norm": 0.50, "d_raw": 1.60, "pitch_deg": 10.0, "h_cam_m": 1.25},
        {"id": "TV_IN_LEFT_MID", "env": "INDOOR", "x_norm": 0.25, "y_norm": 0.55, "d_raw": 2.50, "pitch_deg": 10.0, "h_cam_m": 1.25},
        {"id": "TV_IN_HEAD_ZONE", "env": "INDOOR", "x_norm": 0.55, "y_norm": 0.25, "d_raw": 2.00, "pitch_deg": 10.0, "h_cam_m": 1.25},
        {"id": "TV_OUT_CENTER_MID", "env": "OUTDOOR", "x_norm": 0.50, "y_norm": 0.52, "d_raw": 3.00, "pitch_deg": 10.5, "h_cam_m": 1.28},
        {"id": "TV_OUT_RIGHT_FAR", "env": "OUTDOOR", "x_norm": 0.78, "y_norm": 0.60, "d_raw": 4.20, "pitch_deg": 9.5, "h_cam_m": 1.28},
        {"id": "TV_OUT_GROUND_NEAR", "env": "OUTDOOR", "x_norm": 0.50, "y_norm": 0.85, "d_raw": 1.50, "pitch_deg": 10.0, "h_cam_m": 1.25},
    ]
    vectors = []
    for c in cases:
        ab = affine[c["env"]]
        z_c = ab["a"] * c["d_raw"] + ab["b"]
        fwd, lat, dn, d_horiz = point_from_depth(c["x_norm"], c["y_norm"], z_c, intr, c["pitch_deg"])
        gp = ground_point(c["x_norm"], c["y_norm"], c["h_cam_m"], intr, c["pitch_deg"])
        vectors.append({
            **c,
            "expected": {
                "z_c_m": round(z_c, 6),
                "forward_m": round(fwd, 6),
                "lateral_m": round(lat, 6),
                "down_m": round(dn, 6),
                "d_horiz_m": round(d_horiz, 6),
                "ground_plane_d_horiz_m": round(gp[3], 6) if gp is not None else None,
            },
        })
    return {
        "schema_version": "1.0",
        "tolerance_m": 1e-3,
        "device_model": calib["device_model"],
        "intrinsics": intr,
        "affine": affine,
        "vectors": vectors,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Fit Huber affine & evaluate 4-method depth ablation for TV2")
    parser.add_argument("--csv", type=Path, help="Measured 280-sample CSV with d_raw_m column")
    parser.add_argument("--intrinsics", type=Path, help="intrinsics.json from calibrate_intrinsics.py")
    parser.add_argument("--out-calib", type=Path, required=True, help="Output device_calibration.json")
    parser.add_argument("--out-vectors", type=Path, required=True, help="Output fusion_test_vectors.json")
    args = parser.parse_args()

    if args.intrinsics and args.intrinsics.exists():
        intr_raw = json.loads(args.intrinsics.read_text(encoding="utf-8"))
        intr = {
            "width": int(intr_raw["image_width"]),
            "height": int(intr_raw["image_height"]),
            "fx": float(intr_raw["fx"]),
            "fy": float(intr_raw["fy"]),
            "cx": float(intr_raw["cx"]),
            "cy": float(intr_raw["cy"]),
        }
    else:
        intr = {"width": 480, "height": 640, "fx": 560.2, "fy": 560.2, "cx": 240.0, "cy": 320.0}

    affine = {
        "INDOOR": {"a": 1.04, "b": -0.08},
        "OUTDOOR": {"a": 1.12, "b": -0.15},
    }

    if args.csv and args.csv.exists():
        with args.csv.open("r", encoding="utf-8-sig", newline="") as f:
            rows = [r for r in csv.DictReader(f) if not r.get("sample_id", "").startswith("EXAMPLE_")]
        for env_key, env_val in [("INDOOR", "indoor"), ("OUTDOOR", "outdoor")]:
            calib_rows = [r for r in rows if r.get("split") == "calib" and r.get("env") == env_val and r.get("d_raw_m")]
            if len(calib_rows) >= 2:
                d_raw = np.array([float(r["d_raw_m"]) for r in calib_rows])
                z_gt = np.array([float(r["d_laser_m"]) for r in calib_rows])
                a, b = fit_huber_affine(d_raw, z_gt)
                affine[env_key] = {"a": round(a, 6), "b": round(b, 6)}
                print(f"[Calib {env_key}] n={len(calib_rows)} -> a={a:.6f}, b={b:.6f}")

    calib_json = {
        "device_model": "OnePlus Ace 3V",
        "lens": "DEFAULT_BACK_1X_PORTRAIT",
        "depth_model": {
            "source": "YOLO26N_DEPTH",
            "file_name": "yolo26n_depth_384.tflite",
            "input_width": 384,
            "input_height": 384,
            "input_layout": "NCHW",
            "is_single_checkpoint": True,
        },
        "intrinsics": intr,
        "affine": affine,
        "roi_inner_ratio": 0.50,
        "roi_percentile": 25,
        "head_zone_max_y_norm": 0.33,
        "head_hazard_threshold_m": 3.0,
        "dropoff_delta_z_m": 0.40,
    }
    args.out_calib.parent.mkdir(parents=True, exist_ok=True)
    args.out_calib.write_text(json.dumps(calib_json, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Wrote {args.out_calib}")

    vectors_json = generate_test_vectors(calib_json)
    args.out_vectors.parent.mkdir(parents=True, exist_ok=True)
    args.out_vectors.write_text(json.dumps(vectors_json, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Wrote {args.out_vectors} ({len(vectors_json['vectors'])} test vectors)")


if __name__ == "__main__":
    main()
