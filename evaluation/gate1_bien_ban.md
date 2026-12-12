# Biên bản họp chốt Gate 1 — Cuối Tuần 1

- **Thời gian:** Chủ Nhật, 13/12/2026, ....h.... (30–45 phút)
- **Hình thức:** ☐ Trực tiếp ☐ Online (link: ..........)
- **Thành phần:** ☐ TV1 Triệu Văn Đại ☐ TV2 Hứa Minh Thái ☐ TV3 Tạ Ngọc Rương ☐ TV4 Lý Trọng Nhân
- **Điều phối & thư ký:** TV4 · **Người quyết định Gate:** TV1 (theo tài liệu Pipeline)

## Câu hỏi của Gate 1
> Model Depth có chạy đủ nhanh trên điện thoại test không: **độ trễ P95 (L) ≤ 150 ms**?
> Đạt → giữ **Plan A**. Không đạt → chuyển **Plan B** ngay.

## Chương trình

| # | Nội dung | Người trình bày | Thời lượng |
|---|---|---|---|
| 1 | Mục tiêu buổi họp, nhắc tiêu chí Gate 1 | TV4 | 3 phút |
| 2 | Demo APK v0.1 trên máy thật; bảng FPS YOLO 416 vs 512; L của 2 model Depth | TV3 | 10 phút |
| 3 | MAE sơ bộ của 2 model Depth trên Depth-Test-Set (trong / ngoài) | TV2 | 8 phút |
| 4 | Dữ liệu: khảo sát dataset mở, giấy phép, ảnh Khu A/B | TV1 | 5 phút |
| 5 | core_engine (RingBuffer, QualityGate, Watchdog, Kalman2D), clip H1–H4 | TV4 | 5 phút |
| 6 | Thảo luận và **chốt quyết định** | TV1 quyết, cả nhóm | 10 phút |
| 7 | Rủi ro, việc Tuần 2, ký biên bản | TV4 | 4 phút |

## Bảng số liệu

| Ứng viên | Input | Delegate (GPU/NPU/CPU) | L P50 / P95 (ms) | MAE sơ bộ (Trong / Ngoài) | Đạt Gate 1 (≤ 150 ms)? |
|---|---|---|---|---|---|
| YOLO26n (Detection) | 416 | ........ | ...... / ...... | — (FPS: ......, cần ≥ 15) | ☐ Có ☐ Không |
| YOLO26n (Detection) | 512 | ........ | ...... / ...... | — (FPS: ......, cần ≥ 15) | ☐ Có ☐ Không |
| YOLO26n-depth | 384 / 512 | ........ | ...... / ...... | ...... / ...... | ☐ Có ☐ Không |
| Depth-Anything-V2-Metric-S | 308 × 308 | ........ | ...... / ...... | ...... / ...... | ☐ Có ☐ Không |
| Plan B: FastDepth / Depth 2–3 FPS | ...... | ........ | ...... / ...... | ...... / ...... | ☐ Kích hoạt |

Mục tiêu MAE (tham khảo, đánh giá chính thức ở Tuần 2–3): < 0.20 m (0.8–2.5 m), < 0.45 m (2.5–5 m).
Ghi chú op fallback CPU (nếu có): .................................................................

## Quyết định chốt

- **Model Detection cho Tuần 2:** ☐ YOLO26n 512 px ☐ YOLO26n 416 px ☐ YOLO11n (dự phòng)
- **Phương án Depth cho Tuần 2:** ☐ Plan A: YOLO26n-depth ☐ Plan A: Depth-Anything-V2-Metric ☐ Plan B (FastDepth trong nhà / Depth 2–3 FPS ngoài trời)
- **T_STALE** (= P_max + L_P95 + 100 ms): ☐ giữ 450 / 600 / 750 ms ☐ đổi thành ...... / ...... / ...... ms
- **Thiết bị test chuẩn:** .......................... (Chip: ..................., RAM: ...... GB)
- **Contracts dùng chung:** ☐ giữ FramePacket / SpatialObject / HazardAlert ☐ đổi theo Pipeline (DetectionFrame / DepthResult / Alert)
- **QualityGate do ai tích hợp vào app:** ☐ TV3 (theo Pipeline) ☐ TV4

## Tình trạng đầu ra Tuần 1

| Đầu ra bắt buộc | Phụ trách | Trạng thái | Ghi chú |
|---|---|---|---|
| Gate 1 chốt bằng số đo thật | TV2, TV3 | ☐ Xong ☐ Chưa | |
| APK v0.1 chạy máy thật (CameraX + IMU + YOLO ≥ 15 FPS + SoundPool + rung) | TV3 | ☐ Xong ☐ Chưa | |
| Calib-Set 80 + Depth-Test-Set 200 mẫu | TV2 | ☐ Xong ☐ Chưa | |
| Ảnh Khu A ~250 + Khu B ~150 (đã làm mờ) | TV1 | ☐ Xong ☐ Chưa | |
| 10–15 clip H1–H4 (đã làm mờ) | TV4 + TV1 | ☐ Xong ☐ Chưa | |
| Repo + contracts + core_engine (RingBuffer, QualityGate, Watchdog, Kalman2D, test xanh) | TV4 | ☑ Xong | 47 unit test đạt |

## Rủi ro và hành động

| Rủi ro | Hành động | Người | Hạn |
|---|---|---|---|
| | | | |
| | | | |

## Việc chính Tuần 2

| TV1 | TV2 | TV3 | TV4 |
|---|---|---|---|
| Gộp dữ liệu, fine-tune, ByteTrack, xuất model; chụp Mini-Test | Affine, d_horiz, Free-Space, Ablation | Step, giọng nói, SoundPool, rung, Quality Gate | Risk Scorer, ghép Ring Buffer ↔ Depth theo thời điểm, Step Memory; unit test |

## Ký xác nhận

| TV1 | TV2 | TV3 | TV4 |
|---|---|---|---|
| | | | |
