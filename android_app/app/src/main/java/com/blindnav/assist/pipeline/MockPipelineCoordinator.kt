package com.blindnav.assist.pipeline

import android.util.Log
import com.blindnav.assist.contract.ContractJsonSerializer
import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.FrameImageFormat
import com.blindnav.assist.contract.FrameImageMeta
import com.blindnav.assist.contract.FrameImuSample
import com.blindnav.assist.contract.FramePacket
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.ThermalMode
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
 * Bộ điều phối pipeline end-to-end (TV3 - Ngày 1 & Ngày 2 / Thứ 3).
 *
 * Trách nhiệm:
 * - Tiếp nhận khung hình thật từ CameraX ([processCameraFrame]) hoặc khung giả offline ([stepFrame]).
 * - Đóng gói [FramePacket] khớp `contracts/frame_packet.schema.json` v1.0 của TV4.
 * - Gọi [ObjectDetector] (Mock) và [DepthEstimator] (Mock) trên cùng `frameId` và `timestampNs`
 *   (từ đồng hồ đơn điệu `SystemClock.elapsedRealtimeNanos()`).
 * - Ghi log `elapsedRealtimeNanos` từng bước để TV3 và TV4 kiểm chứng đồng bộ đồng hồ.
 *
 * Giới hạn phạm vi (hết Thứ 3):
 * - KHÔNG chứa Ring Buffer, Kalman Filter, Risk Scorer, Watchdog, TTC (thuộc TV4).
 * - KHÔNG chứa Foreground Service, IMU thật, NPU Spike, SoundPool hay Haptic (thuộc Thứ 4+).
 */
class MockPipelineCoordinator(
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val detector: ObjectDetector,
    private val depthEstimator: DepthEstimator,
    private val logger: PipelineLogger = AndroidPipelineLogger(),
    private val cameraLogStride: Int = 15
) {
    private val lock = Any()

    private var nextFrameId: Long = 0L
    private var lastFrameTimestampNs: Long = -1L
    private var runState: PipelineRunState = PipelineRunState.IDLE
    private var currentMode: Mode = Mode.NORMAL
    private var currentEnvironmentMode: EnvironmentMode = EnvironmentMode.OUTDOOR
    private var latestImuSample: FrameImuSample = FrameImuSample(isPlaceholder = true)
    private var latestSnapshot: MockPipelineSnapshot? = null

    fun getRunState(): PipelineRunState = synchronized(lock) { runState }

    fun getMode(): Mode = synchronized(lock) { currentMode }

    fun getEnvironmentMode(): EnvironmentMode = synchronized(lock) { currentEnvironmentMode }

    fun setMode(mode: Mode) {
        synchronized(lock) { currentMode = mode }
        logger.d(TAG, "[PIPELINE] Staging Mode -> $mode")
    }

    fun setEnvironmentMode(mode: EnvironmentMode) {
        synchronized(lock) { currentEnvironmentMode = mode }
        logger.d(TAG, "[PIPELINE] Contract EnvironmentMode -> $mode")
    }

    /** Cập nhật mẫu IMU thật (đã qua Gait LPF ở Thứ 5) để đóng gói vào [FramePacket.imu]. */
    fun updateImuSample(sample: FrameImuSample) {
        synchronized(lock) { latestImuSample = sample }
    }

    fun cycleEnvironmentMode(): EnvironmentMode {
        val next = synchronized(lock) {
            val values = EnvironmentMode.entries
            val updated = values[(currentEnvironmentMode.ordinal + 1) % values.size]
            currentEnvironmentMode = updated
            updated
        }
        logger.d(TAG, "[PIPELINE] Contract EnvironmentMode -> $next")
        return next
    }

    fun start() {
        synchronized(lock) { runState = PipelineRunState.RUNNING }
        logger.d(TAG, "[PIPELINE] Offline mock started (detector=${detector.detectorName}, depth=${depthEstimator.estimatorName})")
    }

    fun startCameraXMode() {
        synchronized(lock) { runState = PipelineRunState.RUNNING_CAMERAX }
        logger.d(TAG, "[PIPELINE] CameraX live end-to-end started")
    }

    fun pause() {
        val currentNext = synchronized(lock) {
            runState = PipelineRunState.PAUSED
            nextFrameId
        }
        logger.d(TAG, "[PIPELINE] Paused at nextFrameId=$currentNext")
    }

    fun getLatestSnapshot(): MockPipelineSnapshot? = synchronized(lock) { latestSnapshot }

    /**
     * Xử lý 1 khung hình thật đến từ CameraX `ImageAnalysis` (Portrait, 30 FPS, 1x, KEEP_ONLY_LATEST).
     *
     * @param imageMeta Kích thước, góc xoay và định dạng ảnh `YUV_420_888` từ `ImageProxy`.
     * @param capturedTimestampNs Mốc `elapsedRealtimeNanos` đã chuẩn hóa của khung hình CameraX.
     */
    fun processCameraFrame(
        imageMeta: FrameImageMeta,
        capturedTimestampNs: Long
    ): MockPipelineSnapshot {
        return executePipelineStep(
            sourceType = FrameSourceType.CAMERAX_LIVE,
            imageMeta = imageMeta,
            capturedTimestampNs = capturedTimestampNs,
            forceLog = false
        )
    }

    /**
     * Thực thi 1 chu kỳ khung hình giả lập offline (khi chưa bật camera hoặc chạy trong Unit Test).
     */
    fun stepFrame(): MockPipelineSnapshot {
        val capturedNs = clock.elapsedRealtimeNanos()
        val mockPortraitImage = FrameImageMeta(
            width = 480,
            height = 640,
            rotationDeg = 90,
            format = FrameImageFormat.YUV_420_888
        )
        return executePipelineStep(
            sourceType = FrameSourceType.MOCK_OFFLINE,
            imageMeta = mockPortraitImage,
            capturedTimestampNs = capturedNs,
            forceLog = true
        )
    }

    private fun executePipelineStep(
        sourceType: FrameSourceType,
        imageMeta: FrameImageMeta,
        capturedTimestampNs: Long,
        forceLog: Boolean
    ): MockPipelineSnapshot {
        val frameId: Long
        val modeSnapshot: Mode
        val envModeSnapshot: EnvironmentMode
        val imuSnapshot: FrameImuSample
        val stateSnapshot: PipelineRunState
        val isMonotonic: Boolean

        synchronized(lock) {
            frameId = nextFrameId++
            modeSnapshot = currentMode
            envModeSnapshot = currentEnvironmentMode
            imuSnapshot = latestImuSample
            stateSnapshot = runState
            isMonotonic = lastFrameTimestampNs < 0L || capturedTimestampNs > lastFrameTimestampNs
            lastFrameTimestampNs = capturedTimestampNs
        }

        // Bước 1: Đóng gói FramePacket theo contracts/frame_packet.schema.json v1.1 (tách mode nhiệt & environment)
        val thermalMode = when (modeSnapshot) {
            Mode.NORMAL -> ThermalMode.NORMAL
            Mode.MODERATE -> ThermalMode.MODERATE
            Mode.SEVERE_PLAN_B2 -> ThermalMode.SEVERE
        }
        val framePacket = FramePacket(
            frameId = frameId,
            timestampNs = capturedTimestampNs,
            mode = thermalMode,
            environment = envModeSnapshot,
            image = imageMeta,
            imu = imuSnapshot
        )
        val tContractBuiltNs = clock.elapsedRealtimeNanos()

        // Bước 2: Chạy Mock Detector trên cùng (frameId, timestampNs)
        val detectionFrame = detector.detect(frameId = frameId, timestampNs = capturedTimestampNs)
        val tDetectionDoneNs = clock.elapsedRealtimeNanos()

        // Bước 3: Chạy Mock Depth trên cùng (frameId, timestampNs)
        val depthResult = depthEstimator.estimate(detectionFrame = detectionFrame)
        val tDepthDoneNs = clock.elapsedRealtimeNanos()

        val synced = Tv4ContractCompatibility.areFramesSynchronized(detectionFrame, depthResult) &&
            framePacket.frameId == detectionFrame.frameId &&
            framePacket.timestampNs == detectionFrame.timestampNs

        val tPipelineDoneNs = clock.elapsedRealtimeNanos()

        val stepTimestamps = PipelineStepTimestampsNs(
            tFrameCapturedNs = capturedTimestampNs,
            tContractBuiltNs = tContractBuiltNs,
            tDetectionDoneNs = tDetectionDoneNs,
            tDepthDoneNs = tDepthDoneNs,
            tPipelineDoneNs = tPipelineDoneNs
        )

        val snapshot = MockPipelineSnapshot(
            runState = stateSnapshot,
            sourceType = sourceType,
            mode = modeSnapshot,
            environmentMode = envModeSnapshot,
            framePacket = framePacket,
            detectionFrame = detectionFrame,
            depthResult = depthResult,
            stepTimestampsNs = stepTimestamps,
            frameAndTimestampSynced = synced,
            timestampMonotonic = isMonotonic,
            pendingAlert = null
        )

        synchronized(lock) {
            latestSnapshot = snapshot
        }

        val shouldLog = forceLog || frameId == 0L || (cameraLogStride > 0 && frameId % cameraLogStride == 0L)
        if (shouldLog) {
            logStepByStep(snapshot)
        }

        return snapshot
    }

    private fun logStepByStep(snapshot: MockPipelineSnapshot) {
        val ts = snapshot.stepTimestampsNs
        val framePacketJson = ContractJsonSerializer.toFramePacketJson(snapshot.framePacket)

        val detSummary = if (snapshot.detectionFrame.objects.isEmpty()) {
            "none"
        } else {
            snapshot.detectionFrame.objects.joinToString(separator = "; ") { obj ->
                String.format(Locale.US, "#%d:%s(%.2f)", obj.trackId, obj.className, obj.confidence)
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
            "[E2E_STEPS] src=%s | frameId=%d | synced=%s | monotonic=%s | " +
                "tCam=%d -> tContract=%d -> tDet=%d -> tDepth=%d -> tEnd=%d (proc=%.3fms) | " +
                "det=[%s] | depth(%s)=[%s] | freeSpace(L/C/R)=%.2f/%.2f/%.2fm | packet=%s",
            snapshot.sourceType.name,
            snapshot.detectionFrame.frameId,
            snapshot.frameAndTimestampSynced,
            snapshot.timestampMonotonic,
            ts.tFrameCapturedNs,
            ts.tContractBuiltNs,
            ts.tDetectionDoneNs,
            ts.tDepthDoneNs,
            ts.tPipelineDoneNs,
            ts.processingDurationMs,
            detSummary,
            snapshot.depthResult.sourceLabel,
            depthSummary,
            snapshot.depthResult.freeSpaceMeters.leftMeters,
            snapshot.depthResult.freeSpaceMeters.centerMeters,
            snapshot.depthResult.freeSpaceMeters.rightMeters,
            framePacketJson
        )
        logger.d(TAG, message)
    }

    companion object {
        const val TAG: String = "BlindNavMockPipeline"
    }
}
