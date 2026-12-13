package com.blindnav.assist.ui

/**
 * Mô hình trạng thái giao diện kiểm thử Ngày 5 / Thứ 6 (TV3):
 * - Voice Onboarding không cần nhìn màn hình (`H_user` -> `h_cam = 0.74·H`, `L_step = 0.415·H` + căn góc TTS `10°±2°`, `|roll|≤5°`).
 * - IMU (`pitch`, `roll`) + Gait LPF 1.5 Hz.
 * - YOLO26n COCO Benchmark (416 vs 512) + CameraX Foreground Service + NPU Spike Depth + Contracts v1.0 + Mock.
 */
data class MainUiState(
    val appStatusText: String,
    val onboardingStatusText: String,
    val toggleOnboardingButtonText: String,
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
