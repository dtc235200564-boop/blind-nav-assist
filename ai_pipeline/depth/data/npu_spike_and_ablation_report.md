# Báo cáo NPU Spike (Gate 1) & Kế hoạch Ablation Tuần 2 — TV2 (Hứa Minh Thái)

## 1. Bảng ghi nhận kết quả NPU Spike trên máy Android test (TV2 + TV3)
> Ngưỡng **Gate 1:** $L_{P95} \le 150\text{ ms}$ trên GPU/NPU delegate máy thật.

| Ứng viên Model | Input Size | Định dạng | Delegate (GPU/QNN/CPU) | $L_{P50}$ (ms) | $L_{P95}$ (ms) | Fallback CPU? | Đạt Gate 1? |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `YOLO26n-depth` | `384 × 384` | `.tflite` / `.onnx` | ... | ... | ... | ☐ Không / ☐ Có | ☐ Đạt / ☐ Vượt |
| `YOLO26n-depth` | `512 × 512` | `.tflite` / `.onnx` | ... | ... | ... | ☐ Không / ☐ Có | ☐ Đạt / ☐ Vượt |
| `Depth-Anything-V2-Metric-S` (Indoor) | `308 × 308` | `.onnx` / `.tflite` | ... | ... | ... | ☐ Không / ☐ Có | ☐ Đạt / ☐ Vượt |
| `Depth-Anything-V2-Metric-S` (Outdoor) | `308 × 308` | `.onnx` / `.tflite` | ... | ... | ... | ☐ Không / ☐ Có | ☐ Đạt / ☐ Vượt |

**Đề xuất kỹ thuật cho TV1 chốt Gate 1:**
* Nếu `L_P95 <= 150 ms`: Chọn **Plan A** (`YOLO26n-depth` hoặc `Depth-Anything-V2-Metric-Small`).
* Nếu `L_P95 > 150 ms`: Kích hoạt **Plan B** (`FastDepth` trong nhà / Depth 2–3 FPS ngoài trời; nếu `L > 300 ms` ngoài trời chỉ dùng hình học).

---

## 2. Danh sách Ablation đề xuất cho Tuần 2 (chốt với TV1 tại họp Chủ Nhật)
Đánh giá độc lập trên **200 mẫu `Depth-Test-Set`** (100 Indoor Địa điểm B + 100 Outdoor Địa điểm C), tách riêng Indoor & Outdoor theo các chỉ số **MAE (0.8–2.5 m & 2.5–5.0 m)**, **AbsRel (%)**, và **$\delta_1$ (%)**:

1. **Baseline 1 — Chỉ Hình học (`Ground-Plane`):** Tính khoảng cách từ góc `pitch` IMU + `h_cam` (không dùng model Depth).
2. **Baseline 2 — Depth thô (`Raw Depth`):** Dùng đầu ra `D_raw` trực tiếp từ model Depth (chưa fit affine) + chiếu bù `pitch` ra `d_horiz`.
3. **Phương pháp chính — Depth hiệu chuẩn (`Affine-Calibrated Depth`):** Fit Huber `Z_c = a·D_raw + b` trên 80 mẫu `Calib-Set` (40 In / 40 Out) + back-project `intrinsics.json` + xoay bù `pitch` ra `d_horiz`.
4. **Fusion (`Calibrated Depth + Ground-Plane Cross-check`):** Kết hợp Depth hiệu chuẩn với kiểm chéo hình học Ground-Plane cho vật chạm đất.
