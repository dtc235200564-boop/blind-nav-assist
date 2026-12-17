# ai_pipeline/depth/ (TV2 — Depth & Calibration)

## Nội dung thư mục
- `notebooks/01_depth_models_smoke_test.ipynb`: chạy thử `Depth-Anything-V2-Metric-Small` (Indoor/Outdoor, 308x308) và `YOLO26n-depth` (384/512px) trên Python.
- `notebooks/02_export_depth_models.ipynb`: export model Depth sang `.onnx` / `.tflite` kèm `depth_models_spec.json` để chạy NPU Spike trên Android.
- `scripts/calibrate_intrinsics.py`: tạo bảng checkerboard và tính `(fx, fy, cx, cy)` xuất ra `intrinsics.json`.
- `data/checkerboard_9x6.png`: bảng checkerboard 9x6 góc trong.
- `data/depth_measurement_template.csv`: bảng ghi 280 mẫu đo thực địa (80 Calib-Set + 200 Depth-Test-Set).
- `data/laser_measurement_checklist.md`: quy trình đo laser và tách địa điểm A/B/C.
- `data/npu_spike_and_ablation_report.md`: biểu mẫu ghi kết quả NPU Spike (Gate 1) và danh sách Ablation Tuần 2.

## Ghi chú model export
Các file trọng số lớn (`.onnx`, `.tflite`) không commit lên Git theo `CONTRIBUTING.md`, đã đóng gói `exported_depth_models.zip` gửi trực tiếp cho TV3 để chạy benchmark NPU Spike.
