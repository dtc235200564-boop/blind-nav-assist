# Kịch bản quay video kiểm thử H1–H4

Phụ trách: TV4 (quay cùng TV1). Mục đích: có clip thật để (1) phát lại kiểm tra core_engine, (2) đo tỉ lệ phát hiện "k trên n" cho báo cáo.

| Nhóm | Tình huống | Vì sao nguy hiểm |
|---|---|---|
| **H1** | Vật cản tĩnh trên lối đi | Gậy chỉ dò ~1 m, vật to (xe máy đỗ) chắn cả lối |
| **H2** | Hụt chân: bậc xuống, ổ gà, mép vỉa hè | Ngã là chấn thương nặng nhất |
| **H3** | Vật ngang đầu (≤ 3.0 m phía trước) | Gậy quét dưới đất, không chạm tới |
| **H4** | Vật di chuyển cắt ngang | Đến nhanh, cần TTC |

## Chuẩn bị chung (bắt buộc cho MỌI clip)

- **Thiết bị:** đúng máy test của nhóm, ống kính chính **1x**, quay **dọc**, 30 FPS (nếu máy có 60/120 FPS thì ghi rõ).
- **Tư thế:** đeo **trước ngực**, pitch **10° ± 2°** (kiểm tra bằng app đo góc hoặc màn hình debug của TV3), |roll| ≤ 5°.
- **Người quay đi bộ bình thường** (~1.0–1.2 m/s), mắt nhìn đường, **không** bịt mắt.
- **Mốc thời gian sự kiện:** khi vật vào khung hình, người đi cùng **vỗ tay một cái** và nói tên mã clip ở đầu clip. Dùng để gán thời điểm thật (ground truth) khi đo độ trễ.
- **An toàn:** luôn có 1 người đi cạnh. H2 (bậc xuống) và H4 (xe) **không** cho người quay tự đi vào nguy hiểm: dừng trước 1 m, hoặc đứng yên trên vỉa hè để vật đi qua.
- **Quyền riêng tư:** chạy `scripts/auto_blur.py` trước khi chia sẻ; video gốc chỉ để trên máy, **không** đẩy lên Git.

## Đặt tên file

`H<nhóm>_<in|out>_<mô-tả>_<số>.mp4`, ví dụ `H2_out_oga_01.mp4`. Mỗi clip 10–30 giây.

## Danh sách kịch bản

### Trong nhà (Thứ 5) — 7 clip, H1–H3

| Mã | Nhóm | Địa điểm gợi ý | Vật / tình huống | Cách đi | Kết quả mong đợi |
|---|---|---|---|---|---|
| IN-01 | H1 | Hành lang | Ghế đặt giữa lối | Đi thẳng từ 5 m vào, dừng trước 1 m | Báo "Dừng!" khi ≤ 1.2 m (Proximity CRITICAL) |
| IN-02 | H1 | Phòng học | Bàn chắn lệch sang phải | Đi thẳng, vật lệch phải ~0.5 m | Báo "Trái!" (hướng né) |
| IN-03 | H1 | Sảnh | Người đứng yên giữa lối | Đi thẳng vào | Báo trước khi tới 1.2 m |
| IN-04 | H2 | Đầu cầu thang đi xuống | Bậc xuống | Đi chậm tới mép, dừng cách 1 m | Báo bậc xuống, nhắc lại khi ≤ 0.8 m (Step Memory) |
| IN-05 | H2 | Cửa ra vào có bậc | Bậc xuống thấp 1 bậc | Đi qua cửa, dừng trước bậc | Báo bậc xuống |
| IN-06 | H3 | Hành lang | Thanh ngang / biển treo ngang đầu (dán giấy lên cửa, kệ cao) | Đi thẳng vào | Báo vật ngang đầu trong ≤ 3.0 m |
| IN-07 | H1 | Hành lang dài | Không có vật | Đi thẳng 20 giây | **Không** báo gì (đo báo giả) |

### Ngoài trời, Thái Nguyên (Thứ 6) — 8 clip, H1–H4

| Mã | Nhóm | Địa điểm gợi ý | Vật / tình huống | Cách đi | Kết quả mong đợi |
|---|---|---|---|---|---|
| OUT-01 | H1 | Vỉa hè | Cột điện giữa vỉa hè | Đi thẳng vào, dừng trước 1 m | Báo + hướng né |
| OUT-02 | H1 | Vỉa hè trước quán | Xe máy đỗ chắn vỉa hè | Đi thẳng vào | Báo "Dừng!" / hướng né còn trống |
| OUT-03 | H1 | Vỉa hè | Thùng rác / biển quảng cáo chân đế | Đi chéo 30° vào vật | Báo đúng hướng |
| OUT-04 | H2 | Đường có ổ gà (vỉa hè hoặc ngõ vắng xe) | Ổ gà | Đi chậm tới, dừng trước | Báo ổ gà / hố |
| OUT-05 | H2 | Mép vỉa hè xuống lòng đường | Bậc thềm xuống | Đi tới mép, dừng trước 1 m | Báo bậc xuống |
| OUT-06 | H3 | Trước cửa hàng | Mái hiên / biển hiệu thấp / cành cây | Đi thẳng dưới vật | Báo vật ngang đầu |
| OUT-07 | H4 | Ngõ vắng, có người hỗ trợ | Xe máy (bạn trong nhóm lái chậm ~10 km/h) cắt ngang phía trước 3–4 m | **Người quay đứng yên** trên vỉa hè | Báo TTC sau 3 khung xác nhận |
| OUT-08 | H1–H4 | Vỉa hè đông | Đi tự nhiên 30 giây | Đi bình thường | Ghi lại mọi cảnh báo để đếm báo đúng / báo giả |

**Tách địa điểm:** clip trong nhà quay ở 2 tòa/tầng khác nhau; ngoài trời ở 2 đoạn phố khác nhau (Khu A / Khu B). Ghi rõ khu vào nhật ký.

## Nhật ký quay (điền ngay tại chỗ)

| Mã clip | Tên file | Khu (A/B) | Giờ quay | Pitch đo được | Thời tiết / ánh sáng | Có vỗ tay mốc? | Ghi chú |
|---|---|---|---|---|---|---|---|
| IN-01 | | | | | | | |
| … | | | | | | | |

## Cách tính kết quả (Bước 6)

- Mỗi sự kiện: **phát hiện đúng** nếu cảnh báo đúng loại đến trước khi người tới vật.
- Báo cáo dạng **"k trên n"** (ví dụ 9/10) **kèm khoảng tin cậy**, ghi rõ là **kết quả sơ bộ** vì số mẫu nhỏ (~10 sự kiện mỗi loại không đủ khẳng định mục tiêu 92%).
- **Báo giả:** đếm cảnh báo khi không có vật, trên tổng ≥ 30 phút đi đường thực (gộp nhiều clip).
- **Độ trễ vật lý:** quay thêm bằng máy thứ hai ở 120 FPS + ghi âm, đo từ lúc vật vào ngưỡng đến lúc rung/âm thanh. Mục tiêu: Proximity ≤ 350 ms, TTC ≤ 550 ms.
