# ai_pipeline/depth/ (TV2 — Depth & Calibration)

## Nội dung thư mục
- `notebooks/01_depth_models_smoke_test.ipynb`: chạy thử `Depth-Anything-V2-Metric-Small` (Indoor/Outdoor, 308x308) và `YOLO26n-depth` (384/512px) trên Python.
- `notebooks/02_export_depth_models.ipynb`: export model Depth sang `.onnx` / `.tflite` kèm `depth_models_spec.json` để chạy NPU Spike trên Android.
- `scripts/calibrate_intrinsics.py`: tạo bảng checkerboard và tính `(fx, fy, cx, cy)` xuất ra `intrinsics.json`.
- `scripts/fit_affine_and_eval.py`: fit hồi quy Huber `Z_c = a*D_raw + b` (Indoor/Outdoor), xuất `device_calibration.json` và sinh `fusion_test_vectors.json`.
- `data/device_calibration.json`: file cấu hình hiệu chuẩn cho TV3 (`android_app`) và TV4 (`core_engine/CalibrationConfig.kt`). *(Hiện là baseline theo spec OnePlus Ace 3V để TV3/TV4 tích hợp trước; sẽ cập nhật lại sau khi cầm Ace 3V đo 15 ảnh checkerboard + 280 mẫu thực địa).*
- `data/fusion_test_vectors.json`: 6 test vector chuẩn khớp công thức `CameraGeometry` để TV4 kiểm chứng `SpatialFusion`.
- `data/checkerboard_9x6.png`: bảng checkerboard 9x6 góc trong.
- `data/depth_measurement_template.csv`: bảng ghi 280 mẫu đo thực địa (80 Calib-Set + 200 Depth-Test-Set).
- `data/laser_measurement_checklist.md`: quy trình đo laser và tách địa điểm A/B/C.
- `data/npu_spike_and_ablation_report.md`: biểu mẫu ghi kết quả NPU Spike (Gate 1) và danh sách Ablation Tuần 2.

## Ghi chú model export
Các file trọng số lớn (`.onnx`, `.tflite`) không commit lên Git theo `CONTRIBUTING.md`, đã đóng gói `exported_depth_models.zip` gửi trực tiếp cho TV3 để chạy benchmark NPU Spike.
