package com.blindnav.assist.ui

/**
 * Mô hình trạng thái giao diện tối giản cho màn hình kiểm thử Ngày 1 (TV3).
 * Tách biệt hoàn toàn dữ liệu hiển thị khỏi [MainActivity] và logic pipeline.
 */
data class MainUiState(
    val appStatusText: String,
    val detectorStatusText: String,
    val depthStatusText: String,
    val modeAndContractsText: String,
    val frameIdText: String,
    val timestampNsText: String,
    val syncStatusText: String,
    val detectedObjectsText: String,
    val mockDepthText: String,
    val toggleRunButtonText: String
)
