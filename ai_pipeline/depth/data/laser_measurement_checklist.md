# Checklist Đo Laser Thực Địa — TV2 (Hứa Minh Thái)

Dùng cho buổi đo **Thứ 5 (Indoor — 140 mẫu)** và **Thứ 6 (Outdoor Thái Nguyên — 140 mẫu)**, tổng **280 mẫu** nhập vào [depth_measurement_template.csv](./depth_measurement_template.csv).

---

## 1. Dụng cụ & Chuẩn bị trước khi đi đo
- [ ] **Thước laser** (đã kiểm tra pin, bật đơn vị mét `m`, dải đo 0.8–5 m).
- [ ] **Thước dây** (để đo chiều cao đặt camera `h_cam_m` và kiểm chứng `d_horiz_m`).
- [ ] **Điện thoại Android test chuẩn** (đã cài app đọc IMU hiển thị góc `pitch` và `roll` theo thời gian thực, giữ khung dọc **Portrait**).
- [ ] **Bảng/File ghi chép**: Mở sẵn `depth_measurement_template.csv` trên Google Sheets (hoặc sổ tay) và **xóa 4 dòng `EXAMPLE_*`** khi bắt đầu đo thật.
- [ ] **Phụ kiện hỗ trợ (nếu cần):** Dây đeo ngực cố định góc `pitch ≈ 10° ± 2°`, bút/băng dính đánh dấu vị trí đứng ở Địa điểm A/B/C.

---

## 2. Quy tắc tách địa điểm (BẮT BUỘC)
> Tuyệt đối không lấy mẫu `Calib-Set` và `Depth-Test-Set` ở cùng một địa điểm để tránh rò rỉ dữ liệu khi đánh giá sai số.

### Thứ 5 — Indoor (140 mẫu)
- [ ] **40 mẫu `Calib-Set` (`split=calib`, `env=indoor`, `location_id=A`):**
  - Đo tại **Địa điểm A** (ví dụ: hành lang / phòng A).
  - Bắn laser **tại tâm ảnh** (`target_pos=center`), khoảng cách trải đều từ **0.8 m đến 5.0 m**.
- [ ] **100 mẫu `Depth-Test-Set` (`split=test`, `env=indoor`, `location_id=B`):**
  - Di chuyển sang **Địa điểm B khác hẳn Địa điểm A** (tòa nhà hoặc tầng khác hoàn toàn).
  - Đo `d_horiz_m` cho **cả tâm ảnh (`center`) lẫn lệch rìa (`off_center`)** với nhiều loại vật cản (bàn, ghế, tường, cầu thang, vật ngang đầu...).

### Thứ 6 — Outdoor tại Thái Nguyên (140 mẫu)
- [ ] **40 mẫu `Calib-Set` (`split=calib`, `env=outdoor`, `location_id=A`):**
  - Đo tại **Địa điểm A ngoài trời** (ví dụ: đoạn vỉa hè/sân A), bắn laser tại **tâm ảnh** (`center`), dải **0.8–5.0 m**.
- [ ] **100 mẫu `Depth-Test-Set` (`split=test`, `env=outdoor`, `location_id=C`):**
  - Di chuyển sang **Địa điểm C khác hẳn Địa điểm A** (tuyến đường/vỉa hè khác).
  - Đo `d_horiz_m` cho **cả `center` và `off_center`** (cột điện, xe máy đỗ vỉa hè, ổ gà, bậc thềm, người đi bộ...).

---

## 3. Quy trình thao tác cho MỖI mẫu đo (1–280)
1. **Đo `h_cam_m`:** Dùng thước dây đo từ mặt đất lên tâm ống kính camera (cố định chiều cao ngang ngực, ví dụ `1.32 m`, đo lại nếu đổi người cầm).
2. **Căn góc máy (Portrait):** Giữ điện thoại dọc, chỉnh góc chúc `pitch_deg` quanh **`10° ± 2°`**, `roll_deg` gần **`0°`**.
3. **Chụp ảnh:** Chụp và ghi lại đúng tên file `image_file` (ví dụ `calib_in_A_001.jpg`).
4. **Bắn thước laser:**
   * Với `Calib-Set`: Chiếu tia laser đúng vào bề mặt nằm tại **tâm khung hình** → ghi vào `d_laser_m`.
   * Với `Depth-Test-Set`: Đo khoảng cách tới vật thể mục tiêu (cả `center` và `off_center`) → ghi `d_laser_m` và quy đổi/đo trực tiếp khoảng cách ngang chiếu xuống mặt đất **`d_horiz_m`**.
5. **Điền đủ 1 dòng CSV:** Kiểm tra đủ `sample_id`, `split`, `env`, `location_id`, `image_file`, `target_pos`, `d_laser_m`, `d_horiz_m`, `pitch_deg`, `roll_deg`, `h_cam_m`, `object_label`.

---

## 4. Lưu ý tránh sai số khi bắn laser
- **Tránh bề mặt kính, gương, inox bóng hoặc nhựa đen tuyền:** Tia laser dễ xuyên qua hoặc tán xạ sai số; nếu gặp vật cản tối màu/bóng hãy dán tạm mẩu giấy trắng nhám để lấy điểm chuẩn hoặc ghi chú vào cột `note`.
- **Giữ chắc tay / tì máy khi bắn:** Ở khoảng cách `4–5 m`, chỉ cần lệch tay vài độ là điểm laser trượt khỏi vật thể nhỏ (chân ghế, cột nhỏ).
- **Đồng bộ tên ảnh và dòng CSV ngay tại chỗ:** Cứ mỗi **20 mẫu** kiểm tra đối chiếu số lượng ảnh trong điện thoại với số dòng trong file CSV để tránh bị lệch thứ tự.
