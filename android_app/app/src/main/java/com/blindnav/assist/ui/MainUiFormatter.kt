package com.blindnav.assist.ui

import com.blindnav.assist.benchmark.BenchmarkStats
import com.blindnav.assist.benchmark.NpuSpikeRunReport
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.Tv4ContractCompatibility
import com.blindnav.assist.ml.YoloBenchmarkReport
import com.blindnav.assist.ml.YoloBenchmarkRunner
import com.blindnav.assist.mock.depth.MockDepthProfile
import com.blindnav.assist.mock.detector.MockDetectionScenario
import com.blindnav.assist.onboarding.VoiceOnboardingState
import com.blindnav.assist.pipeline.MockPipelineSnapshot
import com.blindnav.assist.pipeline.PipelineRunState
import com.blindnav.assist.sensor.ImuTelemetry
import com.blindnav.assist.service.ForegroundServiceStatus
import java.util.Locale

/**
 * Bộ chuyển đổi trạng thái runtime sang [MainUiState] cho màn hình kiểm thử Ngày 5 / Thứ 6 (TV3).
 */
object MainUiFormatter {

    fun format(
        runState: PipelineRunState,
        mode: Mode,
        environmentMode: EnvironmentMode,
        onboardingState: VoiceOnboardingState,
        imuTelemetry: ImuTelemetry,
        yoloBenchRunning: Boolean,
        yoloBenchReport: YoloBenchmarkReport?,
        fgsStatus: ForegroundServiceStatus,
        cameraTelemetry: CameraTelemetry,
        npuSpikeRunning: Boolean,
        npuSpikeReport: NpuSpikeRunReport?,
        dropFolderPath: String,
        detectorName: String,
        depthName: String,
        detectionScenario: MockDetectionScenario,
        depthProfile: MockDepthProfile,
        snapshot: MockPipelineSnapshot?
    ): MainUiState {
        val toggleFgsLabel = if (fgsStatus.isRunning) {
            "Dừng Camera FGS"
        } else {
            "Bật Camera FGS (Nền)"
        }

        val toggleOfflineLabel = if (runState == PipelineRunState.RUNNING) {
            "Dừng Mock Offline"
        } else {
            "Chạy Mock Offline"
        }

        val toggleOnboardingLabel = if (onboardingState.alignmentActive) {
            "Dừng căn góc giọng nói"
        } else {
            "Bắt đầu căn góc bằng giọng nói"
        }

        val profile = onboardingState.bodyProfile
        val onboardingText = buildString {
            append("TTS: ${onboardingState.ttsLanguageNote}\n")
            append(
                String.format(
                    Locale.US,
                    "Chiều cao H_user = %.1f cm (%.2f m)\n" +
                        "→ h_cam  = 0.74 × H = %.3f m (%.1f cm)\n" +
                        "→ L_step = 0.415 × H = %.3f m (%.1f cm)\n",
                    profile.heightCm,
                    profile.heightMeters,
                    profile.hCamMeters,
                    profile.hCamCm,
                    profile.lStepMeters,
                    profile.lStepCm
                )
            )
            append("Trạng thái căn góc: ${onboardingState.guidanceState.shortLabel}")
            if (onboardingState.alignmentActive && onboardingState.holdElapsedMs > 0L) {
                append(" (${onboardingState.holdElapsedMs}/${onboardingState.holdRequiredMs} ms)")
            }
            append("\nĐã hoàn tất căn góc: ${if (onboardingState.alignmentCompleted) "CÓ (ĐẠT)" else "Chưa"}\n")
            append("Câu TTS gần nhất: \"${onboardingState.lastSpokenMessage}\"")
        }

        val imuText = buildString {
            append("Cảm biến: ${imuTelemetry.source.label} (${if (imuTelemetry.active) "ACTIVE" else "INACTIVE"})\n")
            append(
                String.format(
                    Locale.US,
                    "Góc thô (Raw):      pitch=%+.2f° | roll=%+.2f°\n",
                    imuTelemetry.rawPitchDeg,
                    imuTelemetry.rawRollDeg
                )
            )
            append(
                String.format(
                    Locale.US,
                    "Sau Gait LPF (%.1fHz): pitch=%+.2f° | roll=%+.2f° (delay≈%.0fms)\n",
                    imuTelemetry.gaitLpfCutoffHz,
                    imuTelemetry.filteredPitchDeg,
                    imuTelemetry.filteredRollDeg,
                    imuTelemetry.gaitLpfDelayMs
                )
            )
            val alignStatus = if (imuTelemetry.withinMountTarget) {
                "ĐẠT VÙNG ĐEO NGỰC (pitch 10°±2°, |roll|≤5°)"
            } else {
                "CHƯA VÀO VÙNG MỤC TIÊU (cần pitch 10°±2°, |roll|≤5°)"
            }
            append("Căn góc đeo ngực: $alignStatus\n")
            append("Số mẫu IMU: ${imuTelemetry.sampleCount} | tsNs=${imuTelemetry.lastTimestampNs}")
        }

        val yoloText = when {
            yoloBenchRunning -> "Đang đo FPS YOLO26n COCO (416px vs 512px, Warmup 5 + Đo 30 + NMS)..."
            yoloBenchReport == null -> buildString {
                append("Sẵn sàng đo FPS YOLO26n COCO (Input NCHW [1,3,H,W], Output [1,84,N] + NMS 6 lớp, mục tiêu ≥15 FPS).\n")
                append("Đang chờ TV1 bàn giao yolo26n_coco_416_fp32.tflite & yolo26n_coco_512_fp32.tflite.\n")
                append("Thư mục nạp qua adb push:\n$dropFolderPath")
            }

            yoloBenchReport.discoveredYoloModels.isEmpty() -> buildString {
                append("Thiết bị: ${yoloBenchReport.deviceSummary}\n")
                append("Kết quả quét: CHƯA TÌM THẤY file yolo*.tflite (không giả lập số FPS).\n")
                append("Đẩy file của TV1 vào:\n${yoloBenchReport.dropFolderPath}")
            }

            else -> buildString {
                append("Thiết bị: ${yoloBenchReport.deviceSummary}\n")
                yoloBenchReport.results.forEach { r ->
                    append("\n• ${YoloBenchmarkRunner.formatSummary(r)}")
                }
                append("\n\nKết luận 416 vs 512: ${yoloBenchReport.recommendedModelNote}")
                if (!yoloBenchReport.savedReportPath.isNullOrBlank()) {
                    append("\nĐã lưu báo cáo: ${yoloBenchReport.savedReportPath}")
                }
            }
        }

        val fgsText = buildString {
            append("Foreground Service (type=camera + IMU): ")
            append(if (fgsStatus.isRunning) "ĐANG CHẠY (ACTIVE)" else "ĐÃ DỪNG")
            append("\n")
            append("Tổng khung FGS: ${fgsStatus.totalFgsFrames} | Khung thu khi chạy nền/túi: ${fgsStatus.backgroundFrames}\n")
            append("UI foreground=${fgsStatus.isUiForeground} | Màn hình bật=${fgsStatus.screenInteractive}")
            if (fgsStatus.lastHeartbeatNs > 0L) {
                append("\nHeartbeat cuối: ${fgsStatus.lastHeartbeatNs} ns")
            }
            if (!fgsStatus.lastError.isNullOrBlank()) {
                append("\nLỗi FGS: ${fgsStatus.lastError}")
            }
        }

        val cameraText = buildString {
            append("Trạng thái: ${cameraTelemetry.status.label}\n")
            append(
                String.format(
                    Locale.US,
                    "FPS thực tế: %.1f FPS (target %s) | Tổng khung: %d\n",
                    cameraTelemetry.fps,
                    cameraTelemetry.targetFpsRange,
                    cameraTelemetry.totalFrames
                )
            )
            append(
                String.format(
                    Locale.US,
                    "Ảnh: %dx%d rot=%d° (YUV_420_888) | Ống kính: 1x (zoom=%.2f) | Preview=%s\n",
                    cameraTelemetry.width,
                    cameraTelemetry.height,
                    cameraTelemetry.rotationDeg,
                    cameraTelemetry.zoomRatio,
                    cameraTelemetry.hasPreviewSurface
                )
            )
            append("Backpressure: ${cameraTelemetry.backpressureStrategy}\n")
            append("Nguồn đồng hồ: ${cameraTelemetry.timestampSource}")
            if (!cameraTelemetry.errorMessage.isNullOrBlank()) {
                append("\nChi tiết lỗi: ${cameraTelemetry.errorMessage}")
            }
        }

        val npuText = when {
            npuSpikeRunning -> "Đang chạy LiteRT NPU Spike Depth (Warmup + 30 lượt đo P50/P95)..."
            npuSpikeReport == null -> buildString {
                append("Sẵn sàng chạy LiteRT NPU Spike Depth (Gate 1: L_P95 ≤ 150 ms).\n")
                append("Chờ TV2 bàn giao Depth-Anything-V2-Metric-S / YOLO26n-depth (.tflite) tại:\n$dropFolderPath")
            }

            npuSpikeReport.discoveredModels.isEmpty() -> buildString {
                append("Thiết bị: ${npuSpikeReport.deviceSummary}\n")
                append("GPU Delegate thiết bị: ${if (npuSpikeReport.gpuDelegateSupportedByDevice) "CÓ" else "KHÔNG"}\n")
                append("Chưa tìm thấy file .tflite nào (không giả lập số liệu Gate 1).")
            }

            else -> buildString {
                append("Thiết bị: ${npuSpikeReport.deviceSummary}\n")
                npuSpikeReport.results.forEach { result ->
                    append("\n• ${BenchmarkStats.formatSummary(result)}")
                }
                if (!npuSpikeReport.savedReportPath.isNullOrBlank()) {
                    append("\n\nĐã lưu báo cáo: ${npuSpikeReport.savedReportPath}")
                }
            }
        }

        val detectorStatus = "READY [MOCK] • $detectorName\nKịch bản: ${detectionScenario.displayName}"
        val depthStatus = "READY [MOCK] • $depthName\nCấu hình: ${depthProfile.displayName}"
        val imuSourceNote = if (imuTelemetry.active && imuTelemetry.sampleCount > 0L) {
            "IMU thật sau Gait LPF (pitch=${String.format(Locale.US, "%.2f", imuTelemetry.filteredPitchDeg)}°, roll=${String.format(Locale.US, "%.2f", imuTelemetry.filteredRollDeg)}°)"
        } else {
            "IMU đang chờ mẫu cảm biến đầu tiên (placeholder 0°, 0°)"
        }
        val contractsStatus = buildString {
            append("Contract FramePacket.mode: ${environmentMode.name} (staging Mode: ${mode.name})\n")
            append("Đã nối contracts/ TV4 v${Tv4ContractCompatibility.TV4_SCHEMA_VERSION}: FramePacket + SpatialObject + HazardAlert\n")
            append("FramePacket.imu: $imuSourceNote")
        }

        val spikeBtnText = if (npuSpikeRunning) "Đang đo Depth..." else "NPU Spike Depth"
        val yoloBtnText = if (yoloBenchRunning) "Đang đo YOLO..." else "Đo FPS YOLO (416/512)"

        if (snapshot == null) {
            return MainUiState(
                appStatusText = runState.label,
                onboardingStatusText = onboardingText,
                toggleOnboardingButtonText = toggleOnboardingLabel,
                imuStatusText = imuText,
                yoloBenchStatusText = yoloText,
                fgsStatusText = fgsText,
                cameraStatusText = cameraText,
                npuSpikeStatusText = npuText,
                detectorStatusText = detectorStatus,
                depthStatusText = depthStatus,
                modeAndContractsText = contractsStatus,
                frameIdText = "Chưa có khung hình",
                timestampNsText = "Nguồn đồng hồ: SystemClock.elapsedRealtimeNanos()",
                stepTimingText = "Chưa đo thời gian từng bước",
                syncStatusText = "Chưa kiểm tra",
                detectedObjectsText = "Chưa có dữ liệu vật thể giả lập.",
                mockDepthText = "[MOCK] Chưa có dữ liệu khoảng cách giả lập.",
                toggleFgsCameraButtonText = toggleFgsLabel,
                toggleOfflineMockButtonText = toggleOfflineLabel,
                runNpuSpikeButtonEnabled = !npuSpikeRunning && !yoloBenchRunning,
                runNpuSpikeButtonText = spikeBtnText,
                runYoloBenchButtonEnabled = !yoloBenchRunning && !npuSpikeRunning,
                runYoloBenchButtonText = yoloBtnText
            )
        }

        val detFrame = snapshot.detectionFrame
        val depthResult = snapshot.depthResult
        val steps = snapshot.stepTimestampsNs

        val stepTiming = String.format(
            Locale.US,
            "tCam=%d\ntContract=%d (+%.3f ms)\ntDet=%d (+%.3f ms)\ntDepth=%d (+%.3f ms)\nTổng xử lý mock: %.3f ms",
            steps.tFrameCapturedNs,
            steps.tContractBuiltNs,
            ((steps.tContractBuiltNs - steps.tFrameCapturedNs).coerceAtLeast(0L)) / 1_000_000.0,
            steps.tDetectionDoneNs,
            ((steps.tDetectionDoneNs - steps.tContractBuiltNs).coerceAtLeast(0L)) / 1_000_000.0,
            steps.tDepthDoneNs,
            ((steps.tDepthDoneNs - steps.tDetectionDoneNs).coerceAtLeast(0L)) / 1_000_000.0,
            steps.processingDurationMs
        )

        val objectsFormatted = if (detFrame.objects.isEmpty()) {
            "[MOCK] Không có vật thể nào trong khung hình hiện tại (0 vật thể)."
        } else {
            detFrame.objects.joinToString(separator = "\n") { obj ->
                String.format(
                    Locale.US,
                    "• trackId=%d | lớp=%s (id=%d) | conf=%.2f | bbox=[%.2f, %.2f, %.2f, %.2f]",
                    obj.trackId,
                    obj.className,
                    obj.classId,
                    obj.confidence,
                    obj.bbox.xMin,
                    obj.bbox.yMin,
                    obj.bbox.xMax,
                    obj.bbox.yMax
                )
            }
        }

        val depthFormatted = buildString {
            append("[DỮ LIỆU MOCK — KHÔNG PHẢI KHOẢNG CÁCH THỰC TẾ]\n")
            append("Nguồn: ${depthResult.sourceLabel} (isMock=${depthResult.isMock})\n")
            append(
                String.format(
                    Locale.US,
                    "Free-Space (m): Trái=%.2f m | Giữa=%.2f m | Phải=%.2f m\n",
                    depthResult.freeSpaceMeters.leftMeters,
                    depthResult.freeSpaceMeters.centerMeters,
                    depthResult.freeSpaceMeters.rightMeters
                )
            )
            append("Bậc xuống giả lập (dropOff): ${if (depthResult.dropOffDetected) "CÓ (MOCK)" else "Không"}\n")
            if (depthResult.objectDistances.isEmpty()) {
                append("Khoảng cách vật thể: (không có vật thể)")
            } else {
                append("Khoảng cách ngang vật thể (d_horiz, mét):\n")
                append(
                    depthResult.objectDistances.joinToString(separator = "\n") { est ->
                        String.format(
                            Locale.US,
                            "• trackId=%d (%s): %.2f m [MOCK]",
                            est.trackId,
                            est.className,
                            est.dHorizMeters
                        )
                    }
                )
            }
        }

        val syncText = buildString {
            append(
                if (snapshot.frameAndTimestampSynced) {
                    "Đồng bộ frameId/timestampNs: KHỚP (FramePacket = DetectionFrame = DepthResult)"
                } else {
                    "Đồng bộ frameId/timestampNs: LỆCH — CẦN KIỂM TRA"
                }
            )
            append("\n")
            append(
                if (snapshot.timestampMonotonic) {
                    "Đơn điệu elapsedRealtimeNanos: TĂNG ĐỀU (OK)"
                } else {
                    "Đơn điệu elapsedRealtimeNanos: CẢNH BÁO KHÔNG TĂNG ĐỀU"
                }
            )
        }

        return MainUiState(
            appStatusText = "${runState.label} • Nguồn: ${snapshot.sourceType.label}",
            onboardingStatusText = onboardingText,
            toggleOnboardingButtonText = toggleOnboardingLabel,
            imuStatusText = imuText,
            yoloBenchStatusText = yoloText,
            fgsStatusText = fgsText,
            cameraStatusText = cameraText,
            npuSpikeStatusText = npuText,
            detectorStatusText = detectorStatus,
            depthStatusText = depthStatus,
            modeAndContractsText = contractsStatus,
            frameIdText = "Frame ID: ${detFrame.frameId} (Ảnh: ${snapshot.framePacket.image.width}x${snapshot.framePacket.image.height}, rot=${snapshot.framePacket.image.rotationDeg}°)",
            timestampNsText = "Timestamp (elapsedRealtimeNanos): ${detFrame.timestampNs} ns",
            stepTimingText = stepTiming,
            syncStatusText = syncText,
            detectedObjectsText = objectsFormatted,
            mockDepthText = depthFormatted,
            toggleFgsCameraButtonText = toggleFgsLabel,
            toggleOfflineMockButtonText = toggleOfflineLabel,
            runNpuSpikeButtonEnabled = !npuSpikeRunning && !yoloBenchRunning,
            runNpuSpikeButtonText = spikeBtnText,
            runYoloBenchButtonEnabled = !yoloBenchRunning && !npuSpikeRunning,
            runYoloBenchButtonText = yoloBtnText
        )
    }
}
