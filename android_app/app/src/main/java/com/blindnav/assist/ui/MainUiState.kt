package com.blindnav.assist.ui

/**
 * Mô hình trạng thái giao diện tối giản cho màn hình kiểm thử Ngày 2 / Thứ 3 (TV3):
 * hiển thị CameraX 30 FPS 1x Portrait, kết nối `contracts/` v1.0, log mốc `elapsedRealtimeNanos`
 * từng bước, Mock Detector và Mock Depth.
 */
data class MainUiState(
    val appStatusText: String,
    val cameraStatusText: String,
    val detectorStatusText: String,
    val depthStatusText: String,
    val modeAndContractsText: String,
    val frameIdText: String,
    val timestampNsText: String,
    val stepTimingText: String,
    val syncStatusText: String,
    val detectedObjectsText: String,
    val mockDepthText: String,
    val toggleCameraButtonText: String,
    val toggleOfflineMockButtonText: String
)
