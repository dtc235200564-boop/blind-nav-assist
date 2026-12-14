# ai_pipeline/detection/ (TV1 — Detection, Dataset VN-12 & Model Export)

Phụ trách: **TV1 — Triệu Văn Đại**  
Thiết bị chuẩn: **OnePlus Ace 3V** (`Snapdragon 7+ Gen 3`, `Portrait`, `pitch 10° ± 2°`, `imgsz = 512`).

## Cấu trúc thư mục
- `../classes.yaml`: Nguồn sự thật duy nhất cho 12 lớp (`class_id: 0..11`), khớp `contracts/spatial_object.schema.json` và `YoloPostProcessor.kt` (`[1, 16, N]`).
- `specs/classes_android.json`: Bản JSON của `classes.yaml` để TV3 nạp trực tiếp trong `android_app/app/src/main/assets/`.
- `specs/detector_coco6_spec.json`: Đặc tả tensor của bản `YOLO26n` COCO tạm (`416` & `512` FP32) đã giao TV3 đo FPS.
- `data/dataset_survey_12classes.md`: Bảng khảo sát nguồn mở, License Audit và quy tắc tách tập theo khu vực.
- `data/class_mapping_rules.yaml`: Luật ánh xạ nhãn đa nguồn về `0..11` và cấu hình điền bù nhãn khuyết.
- `scripts/extract_frames.py`: Trích khung hình thưa (`1 FPS`) từ video tự quay Thái Nguyên, tự động xoay dọc `Portrait` và gắn tiền tố khu vực để chống rò rỉ dữ liệu.
- `scripts/merge_and_remap.py`: Gộp nhiều tập YOLO/Roboflow, ánh xạ về 12 lớp, lọc ảnh trùng (SHA-256), cân bằng lớp và chia Train/Val theo nhóm nguồn/khu vực.
- `scripts/pseudo_label_fill.py`: Chạy `YOLO26x` điền bù nhãn `person / motorbike / car / chair / table` bị thiếu trên các tập đơn lớp (chỉ thêm khi `IoU < 0.30` và `conf >= 0.45`).
- `scripts/export_and_verify.py`: Export `YOLO26n` sang LiteRT `.tflite` FP32, kiểm tra `NCHW [1, 3, H, W]` và `[1, 16, N]`, tự sinh `detector_vn12_spec.json` & `classes_android.json`.
- `scripts/evaluate_tiers.py`: Đánh giá `mAP@0.5` và `Recall` theo Tier 1/2/3 trên tập Mini-Test Thái Nguyên, so sánh trực tiếp `COCO-6` vs `VN-12`.
- `notebooks/01_prepare_and_pseudolabel_vn12.ipynb`: Notebook Google Colab chuẩn bị dữ liệu, Auto-Label ảnh Thái Nguyên & điền bù nhãn.
- `notebooks/02_train_and_export_yolo26n_vn12.ipynb`: Notebook Google Colab GPU fine-tune `YOLO26n` (`512px`), export `.tflite` và chạy chấm điểm Mini-Test.
- `tests/test_detection_pipeline.py`: Bộ Unit Test tự động cho toàn bộ script & schema 12 lớp.

## Trọng số Model trên Google Drive (Không commit `.tflite` / `.pt` lên Git)

| Phiên bản | File `.tflite` | Input (`NCHW`) | Output | Trạng thái | Link Google Drive |
|---|---|---|---|---|---|
| COCO-6 Baseline (`416`) | `yolo26n_coco_416_fp32.tflite` | `[1, 3, 416, 416]` | `[1, 84, 3549]` | Đã export & gửi TV3 | *(Dán link Drive nhóm tại đây)* |
| COCO-6 Baseline (`512`) | `yolo26n_coco_512_fp32.tflite` | `[1, 3, 512, 512]` | `[1, 84, 5376]` | Đã export & gửi TV3 | *(Dán link Drive nhóm tại đây)* |
| VN-12 Fine-tuned (`512`) | `yolo26n_vn12_fp32.tflite` | `[1, 3, 512, 512]` | `[1, 16, 5376]` | Chờ train trên Colab | *(Cập nhật sau khi train)* |

## Kiểm thử nhanh trên máy cục bộ
```powershell
python scripts/validate_contracts.py
python -m unittest discover -s ai_pipeline/detection/tests -v
```
