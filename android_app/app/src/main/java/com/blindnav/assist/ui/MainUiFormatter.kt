package com.blindnav.assist.ui

import com.blindnav.assist.benchmark.BenchmarkStats
import com.blindnav.assist.benchmark.NpuSpikeRunReport
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.Tv4ContractCompatibility
import com.blindnav.assist.mock.depth.MockDepthProfile
import com.blindnav.assist.mock.detector.MockDetectionScenario
import com.blindnav.assist.pipeline.MockPipelineSnapshot
import com.blindnav.assist.pipeline.PipelineRunState
import com.blindnav.assist.service.ForegroundServiceStatus
import java.util.Locale

/**
 * Bộ chuyển đổi trạng thái runtime sang văn bản hiển thị [MainUiState] cho màn hình kiểm thử Ngày 3 / Thứ 4.
 */
object MainUiFormatter {

    fun format(
        runState: PipelineRunState,
        mode: Mode,
        environmentMode: EnvironmentMode,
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

        val fgsText = buildString {
            append("Foreground Service (type=camera): ")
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
            npuSpikeRunning -> "Đang chạy LiteRT NPU Spike (Warmup + 30 lượt đo P50/P95)..."
            npuSpikeReport == null -> buildString {
                append("Sẵn sàng chạy LiteRT NPU Spike (Gate 1: L_P95 ≤ 150 ms).\n")
                append("Đang chờ TV2 bàn giao file .tflite (Depth-Anything-V2-Metric-S 308px / YOLO26n-depth 384|512px).\n")
                append("Thư mục nạp model qua adb push:\n$dropFolderPath")
            }

            npuSpikeReport.discoveredModels.isEmpty() -> buildString {
                append("Thiết bị: ${npuSpikeReport.deviceSummary}\n")
                append("Hỗ trợ LiteRT GPU Delegate: ${if (npuSpikeReport.gpuDelegateSupportedByDevice) "CÓ" else "KHÔNG (sẽ fallback CPU)"}\n")
                append("Kết quả quét: CHƯA TÌM THẤY file .tflite nào (không giả lập số liệu Gate 1).\n")
                append("Hướng dẫn: đẩy file .tflite của TV2 vào:\n${npuSpikeReport.dropFolderPath}\nrồi bấm 'Chạy NPU Spike (Gate 1)'.")
            }

            else -> buildString {
                append("Thiết bị: ${npuSpikeReport.deviceSummary}\n")
                append("GPU Delegate thiết bị: ${if (npuSpikeReport.gpuDelegateSupportedByDevice) "CÓ" else "KHÔNG"}\n")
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
        val contractsStatus = buildString {
            append("Contract FramePacket.mode: ${environmentMode.name} (staging Mode: ${mode.name})\n")
            append("Đã nối contracts/ TV4 v${Tv4ContractCompatibility.TV4_SCHEMA_VERSION}: FramePacket + SpatialObject + HazardAlert\n")
            append("IMU: placeholder (0°, 0°) — sẽ tích hợp IMU + Gait LPF ở Thứ 5")
        }

        val spikeBtnText = if (npuSpikeRunning) "Đang đo NPU Spike..." else "Chạy NPU Spike (Gate 1)"

        if (snapshot == null) {
            return MainUiState(
                appStatusText = runState.label,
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
                runNpuSpikeButtonEnabled = !npuSpikeRunning,
                runNpuSpikeButtonText = spikeBtnText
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
            runNpuSpikeButtonEnabled = !npuSpikeRunning,
            runNpuSpikeButtonText = spikeBtnText
        )
    }
}
