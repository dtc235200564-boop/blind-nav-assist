"""Auto-Blur: làm mờ khuôn mặt và biển số xe trong ảnh/video thực địa trước khi chia sẻ.

Cách dùng:
    pip install -r scripts/requirements.txt
    python scripts/auto_blur.py <ảnh|video|thư_mục> -o <thư_mục_đầu_ra>

Ví dụ:
    python scripts/auto_blur.py raw_data/2026-12-11_indoor -o blurred/2026-12-11_indoor
    python scripts/auto_blur.py raw_data/clip01.mp4 -o blurred --face-model yolov8n-face.pt

Bộ phát hiện:
  * Mặc định: Haar Cascade có sẵn trong OpenCV (không cần tải gì, nhưng BỎ SÓT khá nhiều,
    nhất là mặt nghiêng/xa và biển số Việt Nam).
  * Khuyên dùng: model YOLO đã train cho mặt / biển số (--face-model, --plate-model, cần `ultralytics`).

QUAN TRỌNG: luôn xem lại nhanh kết quả trước khi đưa lên Git/Drive. Script chỉ là bước hỗ trợ.

Ghi chú:
  * KHÔNG BAO GIỜ ghi đè file gốc: thư mục đầu ra phải khác và không nằm trong thư mục đầu vào.
  * Video đầu ra KHÔNG có âm thanh (OpenCV không chép audio).
  * Ghi file `blur_report.csv` trong thư mục đầu ra: mỗi file bao nhiêu vùng đã làm mờ.
"""
from __future__ import annotations

import argparse
import csv
import sys
from dataclasses import dataclass, field
from pathlib import Path

import cv2
import numpy as np

IMAGE_EXT = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}
VIDEO_EXT = {".mp4", ".mov", ".avi", ".mkv", ".3gp"}

Box = tuple[int, int, int, int]  # x1, y1, x2, y2


# ----------------------------------------------------------------------------- phát hiện
class HaarDetector:
    """Phát hiện mặt (chính diện + nghiêng) và biển số bằng Haar Cascade của OpenCV."""

    def __init__(self, detect_faces: bool = True, detect_plates: bool = True) -> None:
        if not hasattr(cv2, "CascadeClassifier"):
            raise SystemExit(
                f"OpenCV {cv2.__version__} không còn Haar Cascade. Cài bản 4.x: pip install \"opencv-python>=4.9,<5\"\n"
                "hoặc dùng model YOLO: --no-haar --face-model ... --plate-model ..."
            )
        base = Path(cv2.data.haarcascades)
        self.cascades: list[cv2.CascadeClassifier] = []
        names = []
        if detect_faces:
            names += ["haarcascade_frontalface_default.xml", "haarcascade_profileface.xml"]
        if detect_plates:
            names += ["haarcascade_russian_plate_number.xml"]
        for name in names:
            c = cv2.CascadeClassifier(str(base / name))
            if c.empty():
                raise RuntimeError(f"Không tải được {name}")
            self.cascades.append(c)
        self.profile_idx = names.index("haarcascade_profileface.xml") if detect_faces else -1

    def __call__(self, frame: np.ndarray) -> list[Box]:
        gray = cv2.equalizeHist(cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY))
        w = gray.shape[1]
        boxes: list[Box] = []
        for i, c in enumerate(self.cascades):
            passes = [(gray, False)]
            if i == self.profile_idx:  # cascade nghiêng chỉ bắt mặt quay một phía -> lật ảnh để bắt phía còn lại
                passes.append((cv2.flip(gray, 1), True))
            for img, flipped in passes:
                for x, y, bw, bh in c.detectMultiScale(img, scaleFactor=1.1, minNeighbors=4, minSize=(20, 20)):
                    if flipped:
                        x = w - x - bw
                    boxes.append((int(x), int(y), int(x + bw), int(y + bh)))
        return boxes


class YoloDetector:
    """Dùng model YOLO (ultralytics) đã train cho mặt hoặc biển số. Lấy MỌI lớp của model."""

    def __init__(self, model_path: str, conf: float) -> None:
        try:
            from ultralytics import YOLO
        except ImportError as e:  # pragma: no cover
            raise SystemExit("Cần `pip install ultralytics` để dùng --face-model / --plate-model") from e
        self.model = YOLO(model_path)
        self.conf = conf

    def __call__(self, frame: np.ndarray) -> list[Box]:
        res = self.model.predict(frame, conf=self.conf, verbose=False)[0]
        return [tuple(int(v) for v in b) for b in res.boxes.xyxy.cpu().numpy()]


# ----------------------------------------------------------------------------- làm mờ
def expand(box: Box, pad: float, w: int, h: int) -> Box:
    """Nới rộng hộp thêm `pad` (tỉ lệ) mỗi phía để che kín cả tóc/viền biển."""
    x1, y1, x2, y2 = box
    dx, dy = int((x2 - x1) * pad), int((y2 - y1) * pad)
    return max(0, x1 - dx), max(0, y1 - dy), min(w, x2 + dx), min(h, y2 + dy)


def blur_regions(frame: np.ndarray, boxes: list[Box], pad: float, method: str) -> np.ndarray:
    h, w = frame.shape[:2]
    for box in boxes:
        x1, y1, x2, y2 = expand(box, pad, w, h)
        if x2 - x1 < 2 or y2 - y1 < 2:
            continue
        roi = frame[y1:y2, x1:x2]
        if method == "pixelate":
            small = cv2.resize(roi, (max(1, (x2 - x1) // 12), max(1, (y2 - y1) // 12)), interpolation=cv2.INTER_LINEAR)
            frame[y1:y2, x1:x2] = cv2.resize(small, (x2 - x1, y2 - y1), interpolation=cv2.INTER_NEAREST)
        else:
            k = max(31, ((max(x2 - x1, y2 - y1) // 2) | 1))  # kernel lẻ, đủ lớn để không đọc lại được
            frame[y1:y2, x1:x2] = cv2.GaussianBlur(roi, (k, k), 0)
    return frame


# ----------------------------------------------------------------------------- xử lý file
@dataclass
class Blurrer:
    detectors: list
    pad: float = 0.25
    method: str = "gaussian"
    hold_frames: int = 5  # video: giữ vùng mờ thêm vài khung để không "lộ" khi detector bỏ sót 1-2 khung
    _recent: list[tuple[int, Box]] = field(default_factory=list)

    def detect(self, frame: np.ndarray) -> list[Box]:
        boxes: list[Box] = []
        for d in self.detectors:
            boxes += d(frame)
        return boxes

    def image(self, src: Path, dst: Path) -> int:
        frame = cv2.imread(str(src))
        if frame is None:
            raise ValueError("không đọc được ảnh")
        boxes = self.detect(frame)
        dst.parent.mkdir(parents=True, exist_ok=True)
        if not cv2.imwrite(str(dst), blur_regions(frame, boxes, self.pad, self.method)):
            raise ValueError("không ghi được ảnh")
        return len(boxes)

    def video(self, src: Path, dst: Path) -> int:
        cap = cv2.VideoCapture(str(src))
        if not cap.isOpened():
            raise ValueError("không mở được video")
        fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
        w, h = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)), int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
        dst = dst.with_suffix(".mp4")
        dst.parent.mkdir(parents=True, exist_ok=True)
        out = cv2.VideoWriter(str(dst), cv2.VideoWriter_fourcc(*"mp4v"), fps, (w, h))
        if not out.isOpened():
            cap.release()
            raise ValueError("không tạo được video đầu ra")
        total, idx = 0, 0
        self._recent = []
        try:
            while True:
                ok, frame = cap.read()
                if not ok:
                    break
                boxes = self.detect(frame)
                total += len(boxes)
                self._recent = [(i, b) for i, b in self._recent if idx - i <= self.hold_frames]
                self._recent += [(idx, b) for b in boxes]
                out.write(blur_regions(frame, [b for _, b in self._recent], self.pad, self.method))
                idx += 1
        finally:
            cap.release()
            out.release()
        return total


def collect(inp: Path) -> list[Path]:
    if inp.is_file():
        return [inp]
    return sorted(p for p in inp.rglob("*") if p.suffix.lower() in IMAGE_EXT | VIDEO_EXT)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Làm mờ mặt người và biển số xe trong ảnh/video.")
    ap.add_argument("input", type=Path, help="file ảnh, file video hoặc thư mục")
    ap.add_argument("-o", "--output", type=Path, required=True, help="thư mục đầu ra (không được trùng đầu vào)")
    ap.add_argument("--face-model", help="model YOLO cho mặt người (.pt)")
    ap.add_argument("--plate-model", help="model YOLO cho biển số (.pt)")
    ap.add_argument("--conf", type=float, default=0.25, help="ngưỡng tin cậy cho YOLO (mặc định 0.25, thấp để ít bỏ sót)")
    ap.add_argument("--no-haar", action="store_true", help="tắt Haar Cascade (chỉ dùng YOLO)")
    ap.add_argument("--pad", type=float, default=0.25, help="nới rộng vùng mờ mỗi phía (tỉ lệ, mặc định 0.25)")
    ap.add_argument("--method", choices=["gaussian", "pixelate"], default="gaussian")
    ap.add_argument("--hold", type=int, default=5, help="video: giữ vùng mờ thêm N khung (mặc định 5)")
    args = ap.parse_args(argv)

    inp, out = args.input.resolve(), args.output.resolve()
    if not inp.exists():
        print(f"Không tìm thấy: {inp}", file=sys.stderr)
        return 2
    in_root = inp if inp.is_dir() else inp.parent
    if out == in_root or in_root in out.parents:
        print("Thư mục đầu ra phải KHÁC và KHÔNG nằm trong thư mục đầu vào (tránh ghi đè dữ liệu gốc).", file=sys.stderr)
        return 2

    detectors: list = []
    if not args.no_haar:
        detectors.append(HaarDetector(detect_faces=not args.face_model, detect_plates=not args.plate_model))
    if args.face_model:
        detectors.append(YoloDetector(args.face_model, args.conf))
    if args.plate_model:
        detectors.append(YoloDetector(args.plate_model, args.conf))
    if not detectors:
        print("Không có bộ phát hiện nào (đã --no-haar mà không có --face-model/--plate-model).", file=sys.stderr)
        return 2

    blurrer = Blurrer(detectors, pad=args.pad, method=args.method, hold_frames=args.hold)
    files = collect(inp)
    if not files:
        print("Không có ảnh/video nào để xử lý.")
        return 0

    out.mkdir(parents=True, exist_ok=True)
    errors = 0
    with open(out / "blur_report.csv", "w", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        writer.writerow(["file", "loai", "so_vung_mo", "trang_thai"])
        for i, src in enumerate(files, 1):
            dst = out / src.relative_to(in_root)
            kind = "video" if src.suffix.lower() in VIDEO_EXT else "anh"
            try:
                n = blurrer.video(src, dst) if kind == "video" else blurrer.image(src, dst)
                writer.writerow([src.relative_to(in_root).as_posix(), kind, n, "ok"])
                print(f"[{i}/{len(files)}] {src.name}: {n} vùng")
            except Exception as e:  # noqa: BLE001 - ghi lỗi từng file, xử lý tiếp file khác
                errors += 1
                writer.writerow([src.relative_to(in_root).as_posix(), kind, "", f"loi: {e}"])
                print(f"[{i}/{len(files)}] {src.name}: LỖI {e}", file=sys.stderr)

    print(f"\nXong: {len(files) - errors}/{len(files)} file -> {out}")
    print("Nhớ xem lại nhanh kết quả trước khi chia sẻ (detector có thể bỏ sót).")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
