package com.blindnav.assist.ui

import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.Tv4ContractCompatibility
import com.blindnav.assist.mock.depth.MockDepthProfile
import com.blindnav.assist.mock.detector.MockDetectionScenario
import com.blindnav.assist.pipeline.MockPipelineSnapshot
import com.blindnav.assist.pipeline.PipelineRunState
import java.util.Locale

/**
 * Bộ chuyển đổi dữ liệu từ [CameraTelemetry] + [MockPipelineSnapshot] sang [MainUiState].
 * Tách logic định dạng khỏi [MainActivity] để giữ Activity sạch và dễ bảo trì.
 */
object MainUiFormatter {

    fun format(
        runState: PipelineRunState,
        mode: Mode,
        environmentMode: EnvironmentMode,
        cameraTelemetry: CameraTelemetry,
        detectorName: String,
        depthName: String,
        detectionScenario: MockDetectionScenario,
        depthProfile: MockDepthProfile,
        snapshot: MockPipelineSnapshot?
    ): MainUiState {
        val toggleCameraLabel = if (cameraTelemetry.status == CameraStatus.STREAMING ||
            cameraTelemetry.status == CameraStatus.STARTING
        ) {
            "Dừng CameraX"
        } else {
            "Bật CameraX 1x"
        }

        val toggleOfflineLabel = if (runState == PipelineRunState.RUNNING) {
            "Dừng Mock Offline"
        } else {
            "Chạy Mock Offline"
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
                    "Ảnh: %dx%d rot=%d° (YUV_420_888) | Ống kính: 1x (zoom=%.2f)\n",
                    cameraTelemetry.width,
                    cameraTelemetry.height,
                    cameraTelemetry.rotationDeg,
                    cameraTelemetry.zoomRatio
                )
            )
            append("Backpressure: ${cameraTelemetry.backpressureStrategy}\n")
            append("Nguồn đồng hồ: ${cameraTelemetry.timestampSource}")
            if (!cameraTelemetry.errorMessage.isNullOrBlank()) {
                append("\nChi tiết lỗi: ${cameraTelemetry.errorMessage}")
            }
        }

        val detectorStatus = "READY [MOCK] • $detectorName\nKịch bản: ${detectionScenario.displayName}"
        val depthStatus = "READY [MOCK] • $depthName\nCấu hình: ${depthProfile.displayName}"
        val contractsStatus = buildString {
            append("Contract FramePacket.mode: ${environmentMode.name} (staging Mode: ${mode.name})\n")
            append("Đã nối contracts/ TV4 v${Tv4ContractCompatibility.TV4_SCHEMA_VERSION}: FramePacket + SpatialObject + HazardAlert\n")
            append("IMU: placeholder (0°, 0°) — chờ tích hợp cảm biến IMU thật ở Thứ 5")
        }

        if (snapshot == null) {
            return MainUiState(
                appStatusText = runState.label,
                cameraStatusText = cameraText,
                detectorStatusText = detectorStatus,
                depthStatusText = depthStatus,
                modeAndContractsText = contractsStatus,
                frameIdText = "Chưa có khung hình (bật CameraX 1x hoặc nhấn 'Chạy 1 Frame')",
                timestampNsText = "Nguồn đồng hồ: SystemClock.elapsedRealtimeNanos()",
                stepTimingText = "Chưa đo thời gian từng bước",
                syncStatusText = "Chưa kiểm tra",
                detectedObjectsText = "Chưa có dữ liệu vật thể giả lập.",
                mockDepthText = "[MOCK] Chưa có dữ liệu khoảng cách giả lập.",
                toggleCameraButtonText = toggleCameraLabel,
                toggleOfflineMockButtonText = toggleOfflineLabel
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
            cameraStatusText = cameraText,
            detectorStatusText = detectorStatus,
            depthStatusText = depthStatus,
            modeAndContractsText = contractsStatus,
            frameIdText = "Frame ID: ${detFrame.frameId} (Ảnh: ${snapshot.framePacket.image.width}x${snapshot.framePacket.image.height}, rot=${snapshot.framePacket.image.rotationDeg}°)",
            timestampNsText = "Timestamp (elapsedRealtimeNanos): ${detFrame.timestampNs} ns",
            stepTimingText = stepTiming,
            syncStatusText = syncText,
            detectedObjectsText = objectsFormatted,
            mockDepthText = depthFormatted,
            toggleCameraButtonText = toggleCameraLabel,
            toggleOfflineMockButtonText = toggleOfflineLabel
        )
    }
}
