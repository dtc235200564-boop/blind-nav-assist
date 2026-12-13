package com.blindnav.assist.ui

import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.Tv4ContractCompatibility
import com.blindnav.assist.mock.depth.MockDepthProfile
import com.blindnav.assist.mock.detector.MockDetectionScenario
import com.blindnav.assist.pipeline.MockPipelineSnapshot
import com.blindnav.assist.pipeline.PipelineRunState
import java.util.Locale

/**
 * Bộ chuyển đổi dữ liệu từ [MockPipelineSnapshot] sang chuỗi hiển thị cho [MainUiState].
 * Tách logic định dạng ra khỏi [MainActivity] để giữ Activity gọn và dễ bảo trì.
 */
object MainUiFormatter {

    fun format(
        runState: PipelineRunState,
        mode: Mode,
        detectorName: String,
        depthName: String,
        detectionScenario: MockDetectionScenario,
        depthProfile: MockDepthProfile,
        snapshot: MockPipelineSnapshot?
    ): MainUiState {
        val toggleLabel = if (runState == PipelineRunState.RUNNING) {
            "Tạm dừng giả lập"
        } else {
            "Chạy giả lập liên tục"
        }

        val detectorStatus = "READY [MOCK] • $detectorName\nKịch bản: ${detectionScenario.displayName}"
        val depthStatus = "READY [MOCK] • $depthName\nCấu hình: ${depthProfile.displayName}"
        val contractsStatus = buildString {
            append("Mode staging: ${mode.name}\n")
            append("Sẵn sàng 4 contracts: DetectionFrame, DepthResult, Alert, Mode\n")
            append("Tương thích contracts/ TV4 v${Tv4ContractCompatibility.TV4_SCHEMA_VERSION} (Alert chờ Core Engine TV4)")
        }

        if (snapshot == null) {
            return MainUiState(
                appStatusText = runState.label,
                detectorStatusText = detectorStatus,
                depthStatusText = depthStatus,
                modeAndContractsText = contractsStatus,
                frameIdText = "Chưa có khung hình (nhấn 'Chạy 1 Frame' hoặc 'Chạy giả lập liên tục')",
                timestampNsText = "Nguồn đồng hồ: SystemClock.elapsedRealtimeNanos()",
                syncStatusText = "Chưa kiểm tra",
                detectedObjectsText = "Chưa có dữ liệu vật thể giả lập.",
                mockDepthText = "[MOCK] Chưa có dữ liệu khoảng cách giả lập.",
                toggleRunButtonText = toggleLabel
            )
        }

        val detFrame = snapshot.detectionFrame
        val depthResult = snapshot.depthResult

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

        val syncText = if (snapshot.frameAndTimestampSynced) {
            "KHỚP (DetectionFrame & DepthResult dùng chung frameId=${detFrame.frameId} và timestampNs)"
        } else {
            "LỆCH ĐỒNG BỘ — CẦN KIỂM TRA"
        }

        return MainUiState(
            appStatusText = runState.label,
            detectorStatusText = detectorStatus,
            depthStatusText = depthStatus,
            modeAndContractsText = contractsStatus,
            frameIdText = "Frame ID: ${detFrame.frameId}",
            timestampNsText = "Timestamp (elapsedRealtimeNanos): ${detFrame.timestampNs} ns",
            syncStatusText = syncText,
            detectedObjectsText = objectsFormatted,
            mockDepthText = depthFormatted,
            toggleRunButtonText = toggleLabel
        )
    }
}
