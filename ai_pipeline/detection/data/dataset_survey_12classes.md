# Khảo sát Nguồn Dữ liệu Mở & License Audit (12 Lớp VN-12)

Phụ trách: **TV1 — Triệu Văn Đại**  
Mục tiêu: Tổng hợp dữ liệu sạch, rõ giấy phép học thuật cho **12 lớp vật cản**, kết hợp ảnh tự quay góc đeo dọc trước ngực (`Portrait, pitch 10° ± 2°`) tại nhiều khu vực ở **Thái Nguyên** bằng **OnePlus Ace 3V**.

> **Quy tắc tách tập chống rò rỉ dữ liệu (Location-Disjoint Split):**
> - **Train:** Nguồn mở đã kiểm duyệt License + ảnh tự quay tại các **Khu vực Train (VD: Khu A, B, C)** ở Thái Nguyên (đã Auto-Blur + Auto-Label & duyệt sửa).
> - **Val (15%):** Tách theo nhóm nguồn/tuyến đường độc lập.
> - **Mini-Test (100–150 ảnh):** **100% ảnh tự quay thật bằng OnePlus Ace 3V** tại **Khu vực Test độc lập hoàn toàn** (không xuất hiện trong Train/Val), đã chạy `scripts/auto_blur.py`.

## 1. Bảng License Audit & Nguồn Mở Theo 12 Lớp

| `id` | Lớp mục tiêu | Tier | Nguồn mở đề xuất | Định dạng gốc | Giấy phép (License) | Đơn lớp? (Cần `pseudo_label_fill.py`?) | Số ảnh mục tiêu (Train) | Trạng thái |
|---:|---|:---:|---|---|:---:|:---:|---:|---|
| 0 | `person` | 1 | COCO 2017 (`person`) + ảnh tự quay Thái Nguyên | COCO JSON / YOLO | **CC BY 4.0** | Không (đa lớp) | 800 – 1.200 | ☑ Sẵn sàng |
| 1 | `motorbike` | 1 | COCO 2017 (`motorcycle`) + ảnh tự quay Thái Nguyên | COCO JSON / YOLO | **CC BY 4.0** | Không (đa lớp) | 800 – 1.200 | ☑ Sẵn sàng |
| 2 | `car` | 1 | COCO 2017 (`car`) + ảnh tự quay Thái Nguyên | COCO JSON / YOLO | **CC BY 4.0** | Không (đa lớp) | 600 – 1.000 | ☑ Sẵn sàng |
| 3 | `electric_pole` | 2 | Roboflow Universe (`utility-pole`) / Mapillary Vistas + ảnh Thái Nguyên | YOLO `.txt` / JSON | **CC BY 4.0 / Research** | **Có** (chạy YOLO26x điền bù) | 500 – 900 | ☐ Chọn link Roboflow |
| 4 | `construction_barrier` | 2 | Roboflow Universe (`construction-barrier`) / Mapillary + ảnh Thái Nguyên | YOLO `.txt` | **CC BY 4.0 / CC0** | **Có** (chạy YOLO26x điền bù) | 400 – 800 | ☐ Chọn link Roboflow |
| 5 | `pothole` | 3 | **RDD2022** (nhãn `D40`, đường Châu Á) + Roboflow `pothole` + ảnh Thái Nguyên | VOC XML / YOLO | **CC BY 4.0 / Academic** | **Có** (RDD chỉ vẽ ổ gà!) | 800 – 1.200 | ☐ Tải RDD2022 / Roboflow |
| 6 | `stairs_up` | 2 | Roboflow / Kaggle (`stairs-up-down` tách hướng) + ảnh Thái Nguyên | YOLO `.txt` | **CC BY 4.0 / CC0** | **Có** (chạy YOLO26x điền bù) | 400 – 800 | ☐ Chọn bộ tách hướng |
| 7 | `stairs_down` | 3 | Roboflow / Kaggle (`stairs-up-down` tách hướng) + ảnh Thái Nguyên | YOLO `.txt` | **CC BY 4.0 / CC0** | **Có** (ưu tiên cao nhất!) | 400 – 800 | ☐ Chọn bộ tách hướng |
| 8 | `curb` | 3 | Roboflow (`sidewalk-curb`) / Mapillary + ảnh Thái Nguyên | YOLO `.txt` | **CC BY 4.0 / Research** | **Có** (chạy YOLO26x điền bù) | 400 – 800 | ☐ Chọn link Roboflow |
| 9 | `crosswalk` | 2 | Roboflow (`crosswalk-detection`) / Mapillary + ảnh Thái Nguyên | YOLO `.txt` | **CC BY 4.0 / Research** | **Có** (chạy YOLO26x điền bù) | 500 – 900 | ☐ Chọn link Roboflow |
| 10 | `chair` | 1 | COCO 2017 (`chair`) + ảnh trong nhà Thái Nguyên | COCO JSON / YOLO | **CC BY 4.0** | Không (đa lớp) | 600 – 1.000 | ☑ Sẵn sàng |
| 11 | `table` | 1 | COCO 2017 (`dining table`) + ảnh trong nhà Thái Nguyên | COCO JSON / YOLO | **CC BY 4.0** | Không (đa lớp) | 600 – 1.000 | ☑ Sẵn sàng |

> **Lưu ý về SANPO:** Tập SANPO dùng nhãn phân vùng (segmentation mask) tốn công chuyển đổi sang bounding box; **không dùng** trừ khi dư thời gian.

## 2. Nhật ký Nguồn Thực tế Đã Tải (Điền link trước khi Train)

| Mã nguồn (`source_id`) | Tên dataset & URL | Giấy phép đã xác minh | Số ảnh gốc | Đã xem mẫu 20 ảnh? | Cần `pseudo_label_fill`? |
|---|---|---|---:|:---:|:---:|
| `coco_subset` | COCO 2017 Train/Val (lọc 5 lớp) | CC BY 4.0 | ... | ☑ | Không |
| `rdd2022_pothole` | RDD2022 (`D40` India/Japan/China) | CC BY 4.0 / Academic | ... | ☐ | **Có** |
| `rf_urban_...` | *(Điền URL Roboflow bạn chọn)* | CC BY 4.0 / CC0 | ... | ☐ | **Có** |
| `rf_stairs_...` | *(Điền URL Roboflow tách lên/xuống)* | CC BY 4.0 / CC0 | ... | ☐ | **Có** |
| `tn_chest_train` | Tự quay OnePlus Ace 3V (Khu A, B, C Thái Nguyên) | Nhóm 7 (đã Auto-Blur) | ... | ☐ | Chạy Auto-Label + duyệt |
| `tn_chest_minitest` | Tự quay OnePlus Ace 3V (Khu Test độc lập) | Nhóm 7 (đã Auto-Blur) | 100–150 | ☐ | **Tuyệt đối không Train** |

## 3. Quy tắc Kiểm soát Chất lượng & Gate 2
1. **Loại bỏ nguồn vẽ ẩu / CCTV:** Mở trực tiếp 15–20 ảnh ngẫu nhiên trong mỗi tập Roboflow trước khi tải; bỏ ngay tập toàn góc flycam/CCTV trên cao.
2. **Ngưỡng Gate 2 (Safety-First):** Nếu một lớp trong nhóm phụ (`chair`, `table`) không ảnh hưởng ngoài trời thì dễ lấy từ COCO; nếu lớp khó (`pothole`, `stairs_down`, `curb`) có `< 100` ảnh sạch kể cả sau khi quay Thái Nguyên thì báo nhóm và tăng trọng số nhánh Depth Drop-off/Free-Space.
3. **Ẩn danh bắt buộc:** Toàn bộ ảnh tự quay tại Thái Nguyên phải chạy `python scripts/auto_blur.py <input> -o <output>` và kiểm tra lại bằng mắt trước khi đưa lên Google Drive.
