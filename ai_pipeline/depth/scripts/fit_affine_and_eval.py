"""TV2 Final Sprint: Fit Huber Affine, Evaluate 4-Method Ablation & Free-Space.

Matches Kotlin `CameraGeometry` (`Geometry.kt`) and `CalibrationConfig`
(`CalibrationConfig.kt`), outputs:
  - `device_calibration.json`
  - `fusion_test_vectors.json`
  - `ablation_report.md` (when test rows with `d_raw_m` and `d_horiz_m` are provided)

Usage:
  python ai_pipeline/depth/scripts/fit_affine_and_eval.py \
      --csv ai_pipeline/depth/data/depth_measurement_template.csv \
      --intrinsics ai_pipeline/depth/data/intrinsics.json \
      --out-calib ai_pipeline/depth/data/device_calibration.json \
      --out-vectors ai_pipeline/depth/data/fusion_test_vectors.json \
      --out-ablation ai_pipeline/depth/data/ablation_report.md
"""

import argparse
import csv
import json
import math
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import numpy as np


def fit_huber_affine(d_raw: np.ndarray, z_true: np.ndarray, delta: float = 0.25, n_iter: int = 50) -> Tuple[float, float]:
    """Fit Z_c = a * D_raw + b using IRLS Huber regression."""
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


def analyze_free_space(
    depth_map: np.ndarray,
    intr: Dict[str, float],
    pitch_deg: float,
    h_cam_m: float,
    affine_ab: Dict[str, float],
    head_zone_max_y_norm: float = 0.33,
    head_hazard_threshold_m: float = 3.0,
    dropoff_delta_z_m: float = 0.40,
) -> Dict[str, object]:
    """Reference Free-Space Corridor (LEFT/CENTER/RIGHT), H3 head-level, and H2 drop-off check."""
    h, w = depth_map.shape
    a, b = affine_ab["a"], affine_ab["b"]
    corridors: Dict[str, float] = {}
    for name, (x0, x1) in [("LEFT", (0.0, 0.33)), ("CENTER", (0.33, 0.67)), ("RIGHT", (0.67, 1.0))]:
        c0, c1 = int(x0 * w), int(x1 * w)
        r0, r1 = int(0.35 * h), int(0.85 * h)
        patch = depth_map[r0:r1, c0:c1]
        valid = patch[np.isfinite(patch) & (patch > 0)]
        if valid.size == 0:
            corridors[name] = float("inf")
            continue
        z_c = max(0.05, a * float(np.percentile(valid, 15)) + b)
        _, _, _, d_h = point_from_depth(0.5 * (x0 + x1), 0.6, z_c, intr, pitch_deg)
        corridors[name] = round(d_h, 3)

    # H3 head-level obstacle (top third of image)
    head_patch = depth_map[: max(1, int(head_zone_max_y_norm * h)), int(0.25 * w) : int(0.75 * w)]
    head_valid = head_patch[np.isfinite(head_patch) & (head_patch > 0)]
    head_hazard = False
    head_dist = None
    if head_valid.size > 0:
        z_head = max(0.05, a * float(np.percentile(head_valid, 10)) + b)
        _, _, _, d_head = point_from_depth(0.5, head_zone_max_y_norm * 0.5, z_head, intr, pitch_deg)
        head_dist = round(d_head, 3)
        head_hazard = d_head <= head_hazard_threshold_m

    # H2 drop-off check in bottom-center strip
    bot_patch = depth_map[int(0.80 * h) : int(0.95 * h), int(0.35 * w) : int(0.65 * w)]
    bot_valid = bot_patch[np.isfinite(bot_patch) & (bot_patch > 0)]
    dropoff = False
    if bot_valid.size > 0:
        z_bot = max(0.05, a * float(np.median(bot_valid)) + b)
        _, _, down_m, _ = point_from_depth(0.5, 0.875, z_bot, intr, pitch_deg)
        dropoff = (down_m - h_cam_m) >= dropoff_delta_z_m

    return {
        "corridors_m": corridors,
        "recommended_dir": max(corridors, key=corridors.get),
        "head_hazard_h3": head_hazard,
        "head_dist_m": head_dist,
        "dropoff_h2": dropoff,
    }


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


def evaluate_ablation(rows: List[Dict[str, str]], intr: Dict[str, float], affine: Dict[str, Dict[str, float]]) -> Dict[str, Dict[str, Dict[str, float]]]:
    """Evaluate 4 methods (Ground-Plane, Raw Depth, Calibrated Depth, Fusion) for INDOOR and OUTDOOR."""
    results: Dict[str, Dict[str, Dict[str, float]]] = {}
    for env_key, env_val in [("INDOOR", "indoor"), ("OUTDOOR", "outdoor")]:
        test_rows = [
            r for r in rows
            if r.get("split") == "test" and r.get("env") == env_val and r.get("d_raw_m") and r.get("d_horiz_m")
        ]
        if not test_rows:
            continue
        ab = affine[env_key]
        gt_list, gp_list, raw_list, cal_list, fus_list = [], [], [], [], []
        for r in test_rows:
            u_norm = float(r["u_px"]) / intr["width"] if r.get("u_px") else 0.5
            v_norm = float(r["v_px"]) / intr["height"] if r.get("v_px") else 0.5
            d_raw = float(r["d_raw_m"])
            pitch = float(r.get("pitch_deg") or 10.0)
            h_cam = float(r.get("h_cam_m") or 1.25)
            gt = float(r["d_horiz_m"])

            _, _, _, d_raw_h = point_from_depth(u_norm, v_norm, d_raw, intr, pitch)
            z_c = max(0.05, ab["a"] * d_raw + ab["b"])
            _, _, _, d_cal_h = point_from_depth(u_norm, v_norm, z_c, intr, pitch)
            gp = ground_point(u_norm, v_norm, h_cam, intr, pitch)
            d_gp_h = gp[3] if gp is not None else float("nan")
            # Fusion: blend calibrated depth with ground-plane when ground-plane is valid and <= 3.0m
            if np.isfinite(d_gp_h) and d_gp_h <= 3.0:
                d_fus_h = 0.7 * d_cal_h + 0.3 * d_gp_h
            else:
                d_fus_h = d_cal_h

            gt_list.append(gt)
            gp_list.append(d_gp_h)
            raw_list.append(d_raw_h)
            cal_list.append(d_cal_h)
            fus_list.append(d_fus_h)

        gt_arr = np.array(gt_list)
        results[env_key] = {
            "1_GroundPlane": compute_metrics(np.array(gp_list), gt_arr),
            "2_RawDepth": compute_metrics(np.array(raw_list), gt_arr),
            "3_CalibratedDepth": compute_metrics(np.array(cal_list), gt_arr),
            "4_Fusion": compute_metrics(np.array(fus_list), gt_arr),
        }
    return results


def format_ablation_markdown(ablation: Dict[str, Dict[str, Dict[str, float]]]) -> str:
    """Render ablation evaluation dictionary to Markdown tables."""
    lines = ["# Bảng Ablation 4 Phương pháp Đo Khoảng cách (TV2)", ""]
    if not ablation:
        lines.append("_Chưa có dữ liệu `split=test` kèm `d_raw_m` và `d_horiz_m` để tính Ablation._")
        return "\n".join(lines)
    for env_key, methods in ablation.items():
        lines.append(f"## {env_key}")
        lines.append("| Phương pháp | N | MAE (0.8–2.5 m) | MAE (2.5–5.0 m) | AbsRel (%) | delta_1 (%) |")
        lines.append("| :--- | :---: | :---: | :---: | :---: | :---: |")
        for m_name, m in methods.items():
            lines.append(
                f"| `{m_name}` | {m['n']} | {m['mae_0.8_2.5']} | {m['mae_2.5_5.0']} | {m['abs_rel_pct']}% | {m['delta_1_pct']}% |"
            )
        lines.append("")
    return "\n".join(lines)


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
    parser.add_argument("--out-ablation", type=Path, help="Optional output ablation_report.md")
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

    rows: List[Dict[str, str]] = []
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

    if args.out_ablation:
        ablation = evaluate_ablation(rows, intr, affine)
        md = format_ablation_markdown(ablation)
        args.out_ablation.parent.mkdir(parents=True, exist_ok=True)
        args.out_ablation.write_text(md, encoding="utf-8")
        print(f"Wrote {args.out_ablation}")


if __name__ == "__main__":
    main()
