package vn.blindnav.core

/**
 * Chế độ hoạt động, khớp với `mode` trong contracts/frame_packet.schema.json.
 *
 * Mỗi chế độ quyết định:
 *  - [ringBufferSize]: giữ bao nhiêu khung hình gần nhất (12 / 16 / 20).
 *  - [tStaleMs]: sau bao lâu không có kết quả AI mới thì coi dữ liệu là "cũ" (dùng cho Watchdog, Thứ 4).
 *
 * LƯU Ý: ánh xạ chế độ -> số liệu là đề xuất ban đầu, cần cả nhóm chốt ở họp Gate 1.
 */
enum class Mode(val ringBufferSize: Int, val tStaleMs: Long) {
    INDOOR(ringBufferSize = 12, tStaleMs = 450),
    OUTDOOR(ringBufferSize = 16, tStaleMs = 600),
    OUTDOOR_BUSY(ringBufferSize = 20, tStaleMs = 750),
}
