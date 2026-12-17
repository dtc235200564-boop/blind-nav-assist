package com.blindnav.assist.ui

/**
 * Mô hình trạng thái giao diện cho **APK Final** (TV3 - Final Sprint):
 * chạy 100% On-Device mặc định với `BlindNavCoreEngine` (TV4), 2 model thật (YOLO VN-12 || Depth),
 * Step + Thermal + Volume 1s In/Out + SoundPool + Haptic + DebugOverlay + Pocket Mode + CSV Logger.
 */
data class MainUiState(
    val safetyBannerText: String,
    val bluetoothWarningVisible: Boolean,
    val engineSummaryText: String,
    val sensorsAndThermalText: String,
    val onboardingStatusText: String,
    val toggleOnboardingButtonText: String,
    val imuStatusText: String,
    val yoloBenchStatusText: String,
    val npuSpikeStatusText: String,
    val fgsStatusText: String,
    val cameraStatusText: String,
    val toggleFgsCameraButtonText: String,
    val toggleEnvironmentButtonText: String,
    val toggleDebugMockButtonText: String,
    val runNpuSpikeButtonEnabled: Boolean,
    val runNpuSpikeButtonText: String,
    val runYoloBenchButtonEnabled: Boolean,
    val runYoloBenchButtonText: String
)
