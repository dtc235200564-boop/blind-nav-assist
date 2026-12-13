package com.blindnav.assist.ui

/**
 * Mô hình trạng thái giao diện kiểm thử Ngày 3 / Thứ 4 (TV3):
 * - CameraX Portrait 30 FPS 1x `KEEP_ONLY_LATEST` chạy bên trong `CameraForegroundService` (hỗ trợ chạy nền trong túi).
 * - Bộ đo NPU Spike LiteRT (`P50 / P95 L ≤ 150 ms`, kiểm tra fallback CPU) sẵn sàng đón file `.tflite` từ TV2.
 * - Pipeline end-to-end nối `contracts/` v1.0 + Mock Detector + Mock Depth + log `elapsedRealtimeNanos`.
 */
data class MainUiState(
    val appStatusText: String,
    val fgsStatusText: String,
    val cameraStatusText: String,
    val npuSpikeStatusText: String,
    val detectorStatusText: String,
    val depthStatusText: String,
    val modeAndContractsText: String,
    val frameIdText: String,
    val timestampNsText: String,
    val stepTimingText: String,
    val syncStatusText: String,
    val detectedObjectsText: String,
    val mockDepthText: String,
    val toggleFgsCameraButtonText: String,
    val toggleOfflineMockButtonText: String,
    val runNpuSpikeButtonEnabled: Boolean,
    val runNpuSpikeButtonText: String
)
