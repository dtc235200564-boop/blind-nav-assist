"""Trích khung hình thưa (mặc định 1 FPS) từ video quay góc ngực tại Thái Nguyên.

Gắn tiền tố khu vực (`<location>_<video>_f00001.jpg`) để bước merge_and_remap.py
tách Train / Val theo nhóm khu vực, tránh rò rỉ dữ liệu giữa các frame liền kề.

Ví dụ:
    python ai_pipeline/detection/scripts/extract_frames.py raw_videos/khu_a ^
        -o raw_frames/khu_a --location khu_a --fps 1.0
    python scripts/auto_blur.py raw_frames/khu_a -o blurred_frames/khu_a
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

import cv2

VIDEO_EXTS = {".mp4", ".mov", ".avi", ".mkv", ".3gp"}


def sanitize_token(raw: str) -> str:
    cleaned = "".join(ch if ch.isalnum() or ch in {"-", "_"} else "_" for ch in raw.strip().lower())
    return cleaned.strip("_") or "loc"


def extract_video_frames(
    video_path: Path,
    output_dir: Path,
    location: str,
    target_fps: float = 1.0,
    jpeg_quality: int = 92,
    max_frames: int | None = None,
) -> int:
    """Trích ảnh theo tần suất target_fps từ một file video."""
    if target_fps <= 0:
        raise ValueError("target_fps phải > 0")

    cap = cv2.VideoCapture(str(video_path))
    if not cap.isOpened():
        raise RuntimeError(f"Không mở được video: {video_path}")

    src_fps = cap.get(cv2.CAP_PROP_FPS)
    if not src_fps or src_fps <= 0:
        src_fps = 30.0
    frame_step = max(1, int(round(src_fps / target_fps)))

    output_dir.mkdir(parents=True, exist_ok=True)
    loc_token = sanitize_token(location)
    vid_token = sanitize_token(video_path.stem)

    frame_idx = 0
    saved = 0
    try:
        while True:
            ok, frame = cap.read()
            if not ok:
                break
            if frame_idx % frame_step == 0:
                out_name = f"{loc_token}__{vid_token}__f{frame_idx:06d}.jpg"
                out_path = output_dir / out_name
                cv2.imwrite(str(out_path), frame, [int(cv2.IMWRITE_JPEG_QUALITY), jpeg_quality])
                saved += 1
                if max_frames is not None and saved >= max_frames:
                    break
            frame_idx += 1
    finally:
        cap.release()
    return saved


def collect_videos(input_path: Path) -> list[Path]:
    if input_path.is_file():
        return [input_path] if input_path.suffix.lower() in VIDEO_EXTS else []
    return sorted(p for p in input_path.rglob("*") if p.is_file() and p.suffix.lower() in VIDEO_EXTS)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Trích ảnh 1 FPS từ video góc ngực Thái Nguyên.")
    parser.add_argument("input_path", type=Path, help="File video hoặc thư mục chứa video.")
    parser.add_argument("-o", "--output", type=Path, required=True, help="Thư mục lưu ảnh trích xuất.")
    parser.add_argument("--location", type=str, required=True, help="Tên khu vực (VD: khu_a, khu_test).")
    parser.add_argument("--fps", type=float, default=1.0, help="Số khung hình trích mỗi giây (mặc định: 1.0).")
    parser.add_argument("--max-frames-per-video", type=int, default=None, help="Giới hạn ảnh tối đa mỗi video.")
    args = parser.parse_args(argv)

    videos = collect_videos(args.input_path)
    if not videos:
        print(f"[ERR] Không tìm thấy video trong: {args.input_path}", file=sys.stderr)
        return 1

    total = 0
    for vid in videos:
        n = extract_video_frames(
            video_path=vid,
            output_dir=args.output,
            location=args.location,
            target_fps=args.fps,
            max_frames=args.max_frames_per_video,
        )
        total += n
        print(f"[OK] {vid.name} -> {n} ảnh")

    print(f"\nTổng đã trích: {total} ảnh vào {args.output}")
    print("LƯU Ý QUYỀN RIÊNG TƯ: Chạy tiếp `python scripts/auto_blur.py <thư_mục_ảnh> -o <thư_mục_đã_làm_mờ>` trước khi upload!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
