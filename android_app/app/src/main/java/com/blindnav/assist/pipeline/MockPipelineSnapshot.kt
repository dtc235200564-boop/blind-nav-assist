package com.blindnav.assist.pipeline

import com.blindnav.assist.contract.Alert
import com.blindnav.assist.contract.DepthResult
import com.blindnav.assist.contract.DetectionFrame
import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.FramePacket
import com.blindnav.assist.contract.Mode

/** Trạng thái vòng đời của luồng pipeline khung Android. */
enum class PipelineRunState(val label: String) {
    IDLE("SẴN SÀNG (IDLE)"),
    RUNNING_CAMERAX("ĐANG CHẠY CAMERAX + MOCK END-TO-END"),
    RUNNING("ĐANG CHẠY GIẢ LẬP OFFLINE (MOCK)"),
    PAUSED("TẠM DỪNG (PAUSED)")
}

/** Nguồn sinh khung hình hiện tại đưa vào pipeline. */
enum class FrameSourceType(val label: String) {
    CAMERAX_LIVE("CameraX 1x Portrait (Live)"),
    MOCK_OFFLINE("Mock Generator (Offline)")
}

/**
 * Dấu mốc thời gian `elapsedRealtimeNanos` từng bước trong 1 chu kỳ khung hình (Ngày 2 / Thứ 3),
 * phục vụ kiểm chứng đồng hồ đơn điệu và đo thời gian xử lý từng chặng.
 */
data class PipelineStepTimestampsNs(
    val tFrameCapturedNs: Long,
    val tContractBuiltNs: Long,
    val tDetectionDoneNs: Long,
    val tDepthDoneNs: Long,
    val tPipelineDoneNs: Long
) {
    /** Tổng thời gian chạy từ lúc đóng gói contract đến hết bước Mock Depth (ms). */
    val processingDurationMs: Double
        get() = ((tPipelineDoneNs - tContractBuiltNs).coerceAtLeast(0L)) / 1_000_000.0
}

/**
 * Ảnh chụp đầy đủ của một chu kỳ khung hình end-to-end:
 * CameraX/Mock -> FramePacket (contracts v1.0) -> Mock Detector -> Mock Depth -> sẵn sàng nối Core Engine (TV4).
 */
data class MockPipelineSnapshot(
    val runState: PipelineRunState,
    val sourceType: FrameSourceType,
    val mode: Mode,
    val environmentMode: EnvironmentMode,
    val framePacket: FramePacket,
    val detectionFrame: DetectionFrame,
    val depthResult: DepthResult,
    val stepTimestampsNs: PipelineStepTimestampsNs,
    val frameAndTimestampSynced: Boolean,
    val timestampMonotonic: Boolean,
    val pendingAlert: Alert? = null
)
