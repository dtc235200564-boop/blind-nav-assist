package com.blindnav.assist.pipeline

import android.util.Log
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.Tv4ContractCompatibility
import com.blindnav.assist.mock.depth.DepthEstimator
import com.blindnav.assist.mock.detector.ObjectDetector
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import java.util.Locale

/**
 * Giao diện ghi log tách khỏi [android.util.Log] để Unit Test trên JVM có thể kiểm tra nội dung log.
 */
interface PipelineLogger {
    fun d(tag: String, message: String)
}

/** Triển khai ghi log mặc định ra Android Logcat. */
class AndroidPipelineLogger : PipelineLogger {
    override fun d(tag: String, message: String) {
        Log.d(tag, message)
    }
}

/**
 * Bộ điều phối pipeline giả lập (TV3 - Ngày 1).
 *
 * Trách nhiệm:
 * - Cấp phát `frameId` tăng đều từ 0 và mốc thời gian `timestampNs` từ [MonotonicClock]
 *   (`SystemClock.elapsedRealtimeNanos()`).
 * - Gọi [ObjectDetector] và [DepthEstimator] trên cùng một `frameId` và `timestampNs`.
 * - Xác minh tính nhất quán `frameId` & `timestampNs` giữa `DetectionFrame` và `DepthResult`.
 * - Ghi log cấu trúc từng chu kỳ khung hình để kiểm tra end-to-end.
 *
 * Giới hạn phạm vi:
 * - KHÔNG chứa Ring Buffer, Kalman Filter, Risk Scorer, Watchdog hay TTC (thuộc TV4).
 */
class MockPipelineCoordinator(
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val detector: ObjectDetector,
    private val depthEstimator: DepthEstimator,
    private val logger: PipelineLogger = AndroidPipelineLogger()
) {
    private var nextFrameId: Long = 0L
    private var runState: PipelineRunState = PipelineRunState.IDLE
    private var currentMode: Mode = Mode.NORMAL
    private var latestSnapshot: MockPipelineSnapshot? = null

    fun getRunState(): PipelineRunState = runState

    fun getMode(): Mode = currentMode

    fun setMode(mode: Mode) {
        currentMode = mode
        logger.d(TAG, "[MOCK_PIPELINE] Mode changed -> $mode")
    }

    fun start() {
        runState = PipelineRunState.RUNNING
        logger.d(TAG, "[MOCK_PIPELINE] Started (detector=${detector.detectorName}, depth=${depthEstimator.estimatorName})")
    }

    fun pause() {
        runState = PipelineRunState.PAUSED
        logger.d(TAG, "[MOCK_PIPELINE] Paused at nextFrameId=$nextFrameId")
    }

    fun getLatestSnapshot(): MockPipelineSnapshot? = latestSnapshot

    /**
     * Thực thi đúng 1 chu kỳ khung hình giả lập:
     * 1. Lấy cùng 1 cặp `(frameId, timestampNs)` từ [MonotonicClock].
     * 2. Chạy [ObjectDetector.detect] tạo `DetectionFrame`.
     * 3. Chạy [DepthEstimator.estimate] tạo `DepthResult`.
     * 4. Kiểm tra đồng bộ `frameId`/`timestampNs` và ghi log kết quả.
     */
    fun stepFrame(): MockPipelineSnapshot {
        val frameId = nextFrameId++
        val timestampNs = clock.elapsedRealtimeNanos()

        val detectionFrame = detector.detect(frameId = frameId, timestampNs = timestampNs)
        val depthResult = depthEstimator.estimate(detectionFrame = detectionFrame)
        val synced = Tv4ContractCompatibility.areFramesSynchronized(detectionFrame, depthResult)

        val snapshot = MockPipelineSnapshot(
            runState = runState,
            mode = currentMode,
            detectionFrame = detectionFrame,
            depthResult = depthResult,
            frameAndTimestampSynced = synced,
            pendingAlert = null
        )
        latestSnapshot = snapshot

        logSnapshot(snapshot)
        return snapshot
    }

    private fun logSnapshot(snapshot: MockPipelineSnapshot) {
        val detSummary = if (snapshot.detectionFrame.objects.isEmpty()) {
            "none"
        } else {
            snapshot.detectionFrame.objects.joinToString(separator = "; ") { obj ->
                String.format(
                    Locale.US,
                    "#%d:%s(%.2f)",
                    obj.trackId,
                    obj.className,
                    obj.confidence
                )
            }
        }

        val depthSummary = if (snapshot.depthResult.objectDistances.isEmpty()) {
            "none"
        } else {
            snapshot.depthResult.objectDistances.joinToString(separator = "; ") { est ->
                String.format(Locale.US, "#%d=%.2fm", est.trackId, est.dHorizMeters)
            }
        }

        val message = String.format(
            Locale.US,
            "[MOCK_FRAME] frameId=%d | tsNs=%d | synced=%s | mode=%s | det=[%s] | depth(%s)=[%s] | freeSpace(L/C/R)=%.2f/%.2f/%.2fm | dropOff=%s",
            snapshot.detectionFrame.frameId,
            snapshot.detectionFrame.timestampNs,
            snapshot.frameAndTimestampSynced,
            snapshot.mode.name,
            detSummary,
            snapshot.depthResult.sourceLabel,
            depthSummary,
            snapshot.depthResult.freeSpaceMeters.leftMeters,
            snapshot.depthResult.freeSpaceMeters.centerMeters,
            snapshot.depthResult.freeSpaceMeters.rightMeters,
            snapshot.depthResult.dropOffDetected
        )
        logger.d(TAG, message)
    }

    companion object {
        const val TAG: String = "BlindNavMockPipeline"
    }
}
