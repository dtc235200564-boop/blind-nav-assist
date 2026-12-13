package com.blindnav.assist.ui

/**
 * Mô hình trạng thái giao diện kiểm thử Ngày 4 / Thứ 5 (TV3):
 * - IMU (`pitch`, `roll`) thật + Gait LPF 1.5 Hz đổ trực tiếp vào `FramePacket.imu`.
 * - Bộ đo FPS YOLO26n COCO (416px vs 512px, NCHW `[1,3,H,W]`, Output `[1,84,N]` + NMS).
 * - CameraX Portrait 30 FPS 1x trong `CameraForegroundService` + LiteRT NPU Spike Depth + Mock end-to-end.
 */
data class MainUiState(
    val appStatusText: String,
    val imuStatusText: String,
    val yoloBenchStatusText: String,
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
    val runNpuSpikeButtonText: String,
    val runYoloBenchButtonEnabled: Boolean,
    val runYoloBenchButtonText: String
)
