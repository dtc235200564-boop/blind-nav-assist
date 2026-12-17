"""TV2 Camera Calibration Tool: Generate Checkerboard & Extract intrinsics.json.

Usage:
  1) Generate printable 9x6 checkerboard PNG:
       python scripts/calibrate_intrinsics.py --generate-board --out data/checkerboard_9x6.png
  2) Calibrate from 15-20 Portrait 1x photos of the checkerboard:
       python scripts/calibrate_intrinsics.py --images data/calib_board_photos --square-mm 25 --out data/intrinsics.json
"""

import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image


def generate_checkerboard(out_path: Path, cols: int = 10, rows: int = 7, square_px: int = 140) -> None:
    """Create a checkerboard PNG with (cols-1) x (rows-1) inner corners and white margin."""
    board = np.zeros((rows * square_px, cols * square_px), dtype=np.uint8)
    for r in range(rows):
        for c in range(cols):
            if (r + c) % 2 == 0:
                board[r * square_px : (r + 1) * square_px, c * square_px : (c + 1) * square_px] = 255
    margin = square_px // 2
    canvas = np.full((board.shape[0] + 2 * margin, board.shape[1] + 2 * margin), 255, dtype=np.uint8)
    canvas[margin : margin + board.shape[0], margin : margin + board.shape[1]] = board
    out_path.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(canvas).save(out_path)
    print(f"Saved checkerboard ({cols - 1}x{rows - 1} inner corners) to: {out_path}")


def calibrate_from_folder(images_dir: Path, out_json: Path, inner_cols: int = 9, inner_rows: int = 6, square_mm: float = 25.0) -> None:
    """Run OpenCV checkerboard calibration and export fx, fy, cx, cy to intrinsics.json."""
    import cv2  # Imported here so --generate-board works even without opencv installed

    objp = np.zeros((inner_rows * inner_cols, 3), np.float32)
    objp[:, :2] = np.mgrid[0:inner_cols, 0:inner_rows].T.reshape(-1, 2) * (square_mm / 1000.0)

    objpoints, imgpoints = [], []
    image_size = None
    exts = {".jpg", ".jpeg", ".png", ".bmp"}
    photos = sorted([p for p in images_dir.iterdir() if p.suffix.lower() in exts])
    if not photos:
        raise FileNotFoundError(f"No images found in {images_dir}")

    used = 0
    for p in photos:
        img = cv2.imread(str(p))
        if img is None:
            continue
        gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
        image_size = (gray.shape[1], gray.shape[0])  # (W, H)
        found, corners = cv2.findChessboardCorners(gray, (inner_cols, inner_rows), None)
        if found:
            criteria = (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 30, 0.001)
            corners_refined = cv2.cornerSubPix(gray, corners, (11, 11), (-1, -1), criteria)
            objpoints.append(objp)
            imgpoints.append(corners_refined)
            used += 1
            print(f"  [OK] {p.name}")
        else:
            print(f"  [SKIP] Corner not found: {p.name}")

    if used < 5:
        raise RuntimeError(f"Only {used} valid checkerboard images found; capture at least 10-15 clear photos.")

    rms, mtx, dist, _, _ = cv2.calibrateCamera(objpoints, imgpoints, image_size, None, None)
    data = {
        "image_width": image_size[0],
        "image_height": image_size[1],
        "fx": float(mtx[0, 0]),
        "fy": float(mtx[1, 1]),
        "cx": float(mtx[0, 2]),
        "cy": float(mtx[1, 2]),
        "dist_coeffs": [float(x) for x in dist.ravel()],
        "rms_reprojection_error_px": float(rms),
        "images_used": used,
        "camera_mode": "Portrait 1x main lens",
    }
    out_json.parent.mkdir(parents=True, exist_ok=True)
    out_json.write_text(json.dumps(data, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Saved intrinsics to {out_json} (RMS error: {rms:.4f} px, images used: {used})")


def main() -> None:
    parser = argparse.ArgumentParser(description="Checkerboard generator & camera calibration for TV2")
    parser.add_argument("--generate-board", action="store_true", help="Generate 9x6 checkerboard PNG")
    parser.add_argument("--images", type=Path, help="Folder of checkerboard photos")
    parser.add_argument("--square-mm", type=float, default=25.0, help="Printed square size in mm")
    parser.add_argument("--out", type=Path, required=True, help="Output file (.png or intrinsics.json)")
    args = parser.parse_args()

    if args.generate_board:
        generate_checkerboard(args.out)
    elif args.images:
        calibrate_from_folder(args.images, args.out, square_mm=args.square_mm)
    else:
        parser.error("Specify either --generate-board or --images <folder>")


if __name__ == "__main__":
    main()
