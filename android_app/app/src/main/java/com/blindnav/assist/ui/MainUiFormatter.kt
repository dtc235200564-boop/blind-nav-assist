package com.blindnav.assist.ui

import com.blindnav.assist.feedback.AlertClipSelector
import com.blindnav.assist.benchmark.BenchmarkStats
import com.blindnav.assist.benchmark.NpuSpikeRunReport
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.ml.YoloBenchmarkReport
import com.blindnav.assist.ml.YoloBenchmarkRunner
import com.blindnav.assist.onboarding.VoiceOnboardingState
import com.blindnav.assist.sensor.ImuTelemetry
import com.blindnav.assist.sensor.StepTelemetry
import com.blindnav.assist.sensor.ThermalTelemetry
import com.blindnav.assist.service.ForegroundServiceStatus
import com.blindnav.assist.service.OnDeviceRuntimeStatus
import vn.blindnav.core.Zone
import java.util.Locale

/**
 * Bộ chuyển đổi trạng thái runtime sang [MainUiState] cho APK Final (TV3 - Final Sprint).
 */
object MainUiFormatter {

    fun format(
        runtime: OnDeviceRuntimeStatus,
        onboardingState: VoiceOnboardingState,
        imuTelemetry: ImuTelemetry,
        stepTelemetry: StepTelemetry,
        thermalTelemetry: ThermalTelemetry,
        yoloBenchRunning: Boolean,
        yoloBenchReport: YoloBenchmarkReport?,
        fgsStatus: ForegroundServiceStatus,
        cameraTelemetry: CameraTelemetry,
        npuSpikeRunning: Boolean,
        npuSpikeReport: NpuSpikeRunReport?,
        dropFolderPath: String,
        soundClipStatusNote: String
    ): MainUiState {
        val banner = if (runtime.debugMockFallbackEnabled) {
            "CẢNH BÁO: ĐANG BẬT CHẾ ĐỘ DEBUG MOCK PHỤ — KHÔNG DÙNG DI CHUYỂN THỰC TẾ."
        } else {
            "BLINDNAV ASSIST FINAL (ON-DEVICE) — CHỈ DÙNG THỬ NGHIỆM CÓ GIÁM SÁT, KHÔNG THAY THẾ GẬY DÒ ĐƯỜNG."
        }

        val qText = runtime.lastQuality?.let { q ->
            if (q.passed) {
                String.format(Locale.US, "PASS (sáng=%.0f, mờ=%.0f)", q.brightness, q.blurScore)
            } else {
                String.format(Locale.US, "REJECT:%s (sáng=%.0f, mờ=%.0f)", q.reason?.name ?: "?", q.brightness, q.blurScore)
            }
        } ?: "Chờ khung CameraX"

        val fs = runtime.freeSpace
        val leftStr = fs.zone(Zone.LEFT).nearestObstacleM?.let { String.format(Locale.US, "%.2fm", it) }
            ?: if (fs.zone(Zone.LEFT).free) "Trống" else "?"
        val centerStr = fs.zone(Zone.CENTER).nearestObstacleM?.let { String.format(Locale.US, "%.2fm", it) }
            ?: if (fs.zone(Zone.CENTER).free) "Trống" else "?"
        val rightStr = fs.zone(Zone.RIGHT).nearestObstacleM?.let { String.format(Locale.US, "%.2fm", it) }
            ?: if (fs.zone(Zone.RIGHT).free) "Trống" else "?"

        val alertLine = runtime.lastAlert?.let { a ->
            val dStr = a.distanceM?.let { String.format(Locale.US, "%.2fm", it) } ?: "-"
            "${a.level.name} | ${a.hazardType.name} | hướng=${a.direction.name} | clip=${AlertClipSelector.selectClip(a, runtime.lastAlertClassId)?.name ?: "NONE"} | d=$dStr | fault=${a.faultReason ?: "-"}"
        } ?: "Chưa có cảnh báo"

        val engineSummary = buildString {
            append("BlindNavCoreEngine (TV4): ${if (runtime.engineReady) "ACTIVE (On-Device)" else "CHƯA KHỞI TẠO"}\n")
            append("Mode nhiệt: ${runtime.mode.name} | Môi trường: ${runtime.environment.name} | Watchdog: ${runtime.watchdogState.name}\n")
            append("QualityGate: $qText\n")
            append("Classes (TV1): ${runtime.classesLoadedNote} | Calib (TV2): ${runtime.calibrationLoadedNote}\n")
            append("YOLO: ${runtime.yoloModelNote}\n")
            append("Depth: ${runtime.depthModelNote}\n")
            append(
                String.format(
                    Locale.US,
                    "Tốc độ thật: YOLO=%.1f FPS (%d ms) | Depth=%.1f FPS (%d ms) | Vật theo dõi=%d\n",
                    runtime.yoloFps,
                    runtime.lastYoloMs,
                    runtime.depthFps,
                    runtime.lastDepthMs,
                    runtime.trackedObjects.size
                )
            )
            append("Free-Space: Trái=$leftStr | Giữa=$centerStr | Phải=$rightStr\n")
            append("Cảnh báo gần nhất: $alertLine\n")
            append("Âm thanh SoundPool: $soundClipStatusNote\n")
            append("CSV Telemetry (${runtime.csvRowCount} dòng): ${runtime.csvLogPath ?: "Chưa mở phiên"}")
        }

        val sensorsAndThermal = buildString {
            append(
                String.format(
                    Locale.US,
                    "Nhiệt Android: %s -> Core Mode: %s | Pin: %.1f°C\n",
                    thermalTelemetry.thermalStatusName,
                    thermalTelemetry.mappedCoreMode.name,
                    thermalTelemetry.batteryTempC
                )
            )
            append(
                String.format(
                    Locale.US,
                    "Bước chân: %s | Tổng=%d bước | Trễ HW=%.0f ms\n",
                    stepTelemetry.source.label,
                    stepTelemetry.totalSteps,
                    stepTelemetry.measuredHwLatencyMs
                )
            )
            append("Chuyển In/Out: Giữ phím GIẢM ÂM LƯỢNG 1 giây (đang là ${runtime.environment.name})")
            if (!runtime.lightHintMessage.isNullOrBlank()) {
                append("\nGợi ý ánh sáng (TYPE_LIGHT): ${runtime.lightHintMessage}")
            }
        }

        val profile = onboardingState.bodyProfile
        val onboardingText = buildString {
            append("TTS: ${onboardingState.ttsLanguageNote}\n")
            append(
                String.format(
                    Locale.US,
                    "H_user=%.1f cm -> h_cam=%.3f m (%.1f cm) | L_step=%.3f m (%.1f cm)\n",
                    profile.heightCm,
                    profile.hCamMeters,
                    profile.hCamCm,
                    profile.lStepMeters,
                    profile.lStepCm
                )
            )
            append("Căn góc: ${onboardingState.guidanceState.shortLabel}")
            if (onboardingState.alignmentActive && onboardingState.holdElapsedMs > 0L) {
                append(" (${onboardingState.holdElapsedMs}/${onboardingState.holdRequiredMs} ms)")
            }
            append("\nHoàn tất căn góc: ${if (onboardingState.alignmentCompleted) "CÓ (ĐẠT)" else "Chưa"} | Câu TTS: \"${onboardingState.lastSpokenMessage}\"")
        }

        val imuText = String.format(
            Locale.US,
            "Nguồn: %s (%s) | Mẫu=%d\nRaw: pitch=%+.2f° roll=%+.2f° | Gait LPF (%.1fHz): pitch=%+.2f° roll=%+.2f° yaw=%+.1f°\nVùng 10°±2°, |roll|≤5°: %s",
            imuTelemetry.source.label,
            if (imuTelemetry.active) "ACTIVE" else "INACTIVE",
            imuTelemetry.sampleCount,
            imuTelemetry.rawPitchDeg,
            imuTelemetry.rawRollDeg,
            imuTelemetry.gaitLpfCutoffHz,
            imuTelemetry.filteredPitchDeg,
            imuTelemetry.filteredRollDeg,
            imuTelemetry.yawDeg,
            if (imuTelemetry.withinMountTarget) "ĐẠT" else "CHƯA ĐẠT"
        )

        val yoloText = when {
            yoloBenchRunning -> "Đang đo FPS YOLO26n (416 vs 512, Warmup 5 + Đo 30 + NMS)..."
            yoloBenchReport == null -> "Sẵn sàng đo FPS YOLO26n (mục tiêu ≥15 FPS). Đẩy .tflite vào:\n$dropFolderPath"
            yoloBenchReport.discoveredYoloModels.isEmpty() -> "Chưa tìm thấy file yolo*.tflite tại:\n${yoloBenchReport.dropFolderPath}"
            else -> buildString {
                append("${yoloBenchReport.deviceSummary}\n")
                yoloBenchReport.results.forEach { append("• ${YoloBenchmarkRunner.formatSummary(it)}\n") }
                append("Đề xuất: ${yoloBenchReport.recommendedModelNote}")
                if (!yoloBenchReport.savedReportPath.isNullOrBlank()) {
                    append("\nFile: ${yoloBenchReport.savedReportPath}")
                }
            }
        }

        val npuText = when {
            npuSpikeRunning -> "Đang chạy NPU Spike Depth (P50/P95, Gate 1 ≤ 150 ms)..."
            npuSpikeReport == null -> "Sẵn sàng đo Gate 1 Depth (L_P95 ≤ 150 ms). Đẩy .tflite vào:\n$dropFolderPath"
            npuSpikeReport.discoveredModels.isEmpty() -> "Chưa tìm thấy file .tflite nào (GPU thiết bị: ${if (npuSpikeReport.gpuDelegateSupportedByDevice) "CÓ" else "KHÔNG"})."
            else -> buildString {
                append("${npuSpikeReport.deviceSummary}\n")
                npuSpikeReport.results.forEach { append("• ${BenchmarkStats.formatSummary(it)}\n") }
                if (!npuSpikeReport.savedReportPath.isNullOrBlank()) {
                    append("File: ${npuSpikeReport.savedReportPath}")
                }
            }
        }

        val fgsText = buildString {
            append("CameraForegroundService: ${if (fgsStatus.isRunning) "ĐANG CHẠY NỀN (ACTIVE)" else "ĐÃ DỪNG"}\n")
            append("Tổng khung: ${fgsStatus.totalFgsFrames} | Khung nền/túi đeo: ${fgsStatus.backgroundFrames} | Màn hình bật: ${fgsStatus.screenInteractive}")
            if (!fgsStatus.lastError.isNullOrBlank()) {
                append("\nLỗi: ${fgsStatus.lastError}")
            }
        }

        val cameraText = String.format(
            Locale.US,
            "%s | FPS=%.1f (target %s) | %dx%d rot=%d° | 1x (zoom=%.2f) | %s",
            cameraTelemetry.status.label,
            cameraTelemetry.fps,
            cameraTelemetry.targetFpsRange,
            cameraTelemetry.width,
            cameraTelemetry.height,
            cameraTelemetry.rotationDeg,
            cameraTelemetry.zoomRatio,
            cameraTelemetry.timestampSource
        )

        return MainUiState(
            safetyBannerText = banner,
            bluetoothWarningVisible = runtime.bluetoothWarningActive,
            engineSummaryText = engineSummary,
            sensorsAndThermalText = sensorsAndThermal,
            onboardingStatusText = onboardingText,
            toggleOnboardingButtonText = if (onboardingState.alignmentActive) "Dừng căn góc" else "Căn góc giọng nói",
            imuStatusText = imuText,
            yoloBenchStatusText = yoloText,
            npuSpikeStatusText = npuText,
            fgsStatusText = fgsText,
            cameraStatusText = cameraText,
            toggleFgsCameraButtonText = if (fgsStatus.isRunning) "Dừng Hệ thống" else "Bật hệ thống",
            toggleEnvironmentButtonText = "Đổi In/Out",
            toggleDebugMockButtonText = if (runtime.debugMockFallbackEnabled) "Tắt Mock" else "Bật Mock",
            runNpuSpikeButtonEnabled = !npuSpikeRunning && !yoloBenchRunning,
            runNpuSpikeButtonText = if (npuSpikeRunning) "Đang đo Depth..." else "NPU Spike Depth",
            runYoloBenchButtonEnabled = !yoloBenchRunning && !npuSpikeRunning,
            runYoloBenchButtonText = if (yoloBenchRunning) "Đang đo YOLO..." else "Đo FPS YOLO"
        )
    }
}
