package vn.blindnav.core

/**
 * Chế độ hệ thống theo tài liệu Pipeline (Bước 4): đổi theo TRẠNG THÁI NHIỆT của điện thoại.
 * Máy càng nóng -> AI chạy càng thưa -> phải giữ nhiều khung hơn và chờ lâu hơn trước khi coi dữ liệu là "cũ".
 *
 * | Chế độ        | Khi nào                 | Depth / YOLO        | Ring Buffer | T_STALE |
 * |---------------|-------------------------|---------------------|-------------|---------|
 * | NORMAL        | nhiệt bình thường       | 5–8 / 15–20 FPS     | 12 khung    | 450 ms  |
 * | MODERATE      | Android báo MODERATE    | 3–4 / 12–15 FPS     | 16 khung    | 600 ms  |
 * | SEVERE        | SEVERE hoặc Plan B2     | 2–3 / 10–12 FPS     | 20 khung    | 750 ms  |
 *
 * T_STALE = P_max + L_P95 + 100 ms (mặc định khi L_P95 ≤ 150 ms). Chốt lại sau Gate 1 nếu L_P95 khác.
 * Mỗi lần đổi chế độ phải đổi CẢ Ring Buffer ([DynamicRingBuffer.resizeFor]) VÀ T_STALE ([ModeAwareWatchdog.setMode]).
 */
enum class Mode(val ringBufferSize: Int, val tStaleMs: Long) {
    NORMAL(ringBufferSize = 12, tStaleMs = 450),
    MODERATE(ringBufferSize = 16, tStaleMs = 600),
    SEVERE(ringBufferSize = 20, tStaleMs = 750),
}
