package vn.blindnav.core

/**
 * Môi trường di chuyển của người dùng, tách biệt hoàn toàn với [Mode] (chế độ tải/nhiệt).
 *
 * - [INDOOR]: Trong nhà — dùng cặp hệ số hiệu chuẩn affine `(a_in, b_in)` / checkpoint Indoor (TV2).
 * - [OUTDOOR]: Ngoài trời — dùng cặp hệ số hiệu chuẩn affine `(a_out, b_out)` / checkpoint Outdoor (TV2).
 *
 * Người dùng chuyển thủ công (giữ phím giảm âm lượng 1 giây hoặc giọng nói); cảm biến ánh sáng
 * chỉ gợi ý nhắc để tránh chuyển nhầm tại cửa kính/sảnh ra vào.
 */
enum class Environment {
    INDOOR,
    OUTDOOR,
}
