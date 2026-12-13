package com.blindnav.assist.pipeline

import com.blindnav.assist.contract.Alert
import com.blindnav.assist.contract.DepthResult
import com.blindnav.assist.contract.DetectionFrame
import com.blindnav.assist.contract.Mode

/** Trạng thái vòng đời của luồng giả lập (Mock Pipeline). */
enum class PipelineRunState(val label: String) {
    IDLE("SẴN SÀNG (IDLE)"),
    RUNNING("ĐANG CHẠY GIẢ LẬP (RUNNING - MOCK)"),
    PAUSED("TẠM DỪNG (PAUSED)")
}

/**
 * Ảnh chụp đầy đủ của một chu kỳ khung hình giả lập sau khi đi qua Mock Detector và Mock Depth.
 *
 * Lưu ý phạm vi Ngày 1:
 * - [pendingAlert] luôn `null` ở Ngày 1 vì TV3 KHÔNG cài đặt Risk Scorer / Watchdog / TTC
 *   (các module đó thuộc Core Engine của TV4). Trường này giữ sẵn để tiếp nhận [Alert] từ TV4.
 */
data class MockPipelineSnapshot(
    val runState: PipelineRunState,
    val mode: Mode,
    val detectionFrame: DetectionFrame,
    val depthResult: DepthResult,
    val frameAndTimestampSynced: Boolean,
    val pendingAlert: Alert? = null
)
