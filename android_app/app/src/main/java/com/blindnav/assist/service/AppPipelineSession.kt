package com.blindnav.assist.service

import androidx.camera.view.PreviewView
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.contract.FrameImuSample
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.detector.MockObjectDetector
import com.blindnav.assist.pipeline.MockPipelineCoordinator
import com.blindnav.assist.sensor.ImuTelemetry
import com.blindnav.assist.time.AndroidMonotonicClock
import java.lang.ref.WeakReference

/**
 * Trạng thái hoạt động của [CameraForegroundService] giúp xác minh camera & IMU vẫn hoạt động
 * đều đặn ngay cả khi app chuyển xuống nền (túi đeo ngực / tắt màn hình).
 */
data class ForegroundServiceStatus(
    val isRunning: Boolean = false,
    val isUiForeground: Boolean = true,
    val screenInteractive: Boolean = true,
    val totalFgsFrames: Long = 0L,
    val backgroundFrames: Long = 0L,
    val lastHeartbeatNs: Long = 0L,
    val lastError: String? = null
)

/**
 * Phiên dùng chung trong tiến trình ứng dụng để [CameraForegroundService] và [com.blindnav.assist.ui.MainActivity]
 * chia sẻ cùng 1 bộ `MockPipelineCoordinator`, `CameraTelemetry`, `ImuTelemetry` và `ForegroundServiceStatus`.
 */
object AppPipelineSession {

    val clock = AndroidMonotonicClock()
    val mockDetector = MockObjectDetector()
    val mockDepthEstimator = MockDepthEstimator()
    val pipelineCoordinator = MockPipelineCoordinator(
        clock = clock,
        detector = mockDetector,
        depthEstimator = mockDepthEstimator
    )

    @Volatile
    var latestCameraTelemetry: CameraTelemetry = CameraTelemetry()
        private set

    @Volatile
    var latestImuTelemetry: ImuTelemetry = ImuTelemetry()
        private set

    @Volatile
    var fgsStatus: ForegroundServiceStatus = ForegroundServiceStatus()
        private set

    private var previewRef: WeakReference<PreviewView>? = null
    private var previewAttachCallback: ((PreviewView?) -> Unit)? = null
    private var uiListener: (() -> Unit)? = null
    private var imuObserver: ((ImuTelemetry) -> Unit)? = null

    fun setUiListener(listener: (() -> Unit)?) {
        uiListener = listener
    }

    /** Cho phép Voice Onboarding nhận mẫu IMU đã lọc Gait LPF theo thời gian thực. */
    fun setImuObserver(observer: ((ImuTelemetry) -> Unit)?) {
        imuObserver = observer
    }

    fun registerServicePreviewHandler(handler: ((PreviewView?) -> Unit)?) {
        previewAttachCallback = handler
    }

    /** Gọi từ `MainActivity.onStart()` để gắn lại Preview khi người dùng mở màn hình. */
    fun attachPreview(previewView: PreviewView) {
        previewRef = WeakReference(previewView)
        fgsStatus = fgsStatus.copy(isUiForeground = true)
        previewAttachCallback?.invoke(previewView)
        notifyUi()
    }

    /** Gọi từ `MainActivity.onStop()` — tháo Preview nhưng GIỮ NGUYÊN Foreground Service chạy nền. */
    fun detachPreview() {
        previewRef = null
        fgsStatus = fgsStatus.copy(isUiForeground = false)
        previewAttachCallback?.invoke(null)
        notifyUi()
    }

    fun updateCameraTelemetry(telemetry: CameraTelemetry) {
        latestCameraTelemetry = telemetry
        notifyUi()
    }

    /** Cập nhật dữ liệu IMU thật (đã qua Gait LPF) và đẩy thẳng vào `FramePacket.imu`. */
    fun updateImuTelemetry(telemetry: ImuTelemetry) {
        latestImuTelemetry = telemetry
        pipelineCoordinator.updateImuSample(
            FrameImuSample(
                pitchDeg = telemetry.filteredPitchDeg,
                rollDeg = telemetry.filteredRollDeg,
                stepDetected = false,
                isPlaceholder = !telemetry.active || telemetry.sampleCount == 0L
            )
        )
        imuObserver?.invoke(telemetry)
        notifyUi()
    }

    fun updateFgsStatus(transform: (ForegroundServiceStatus) -> ForegroundServiceStatus) {
        fgsStatus = transform(fgsStatus)
        notifyUi()
    }

    fun getAttachedPreview(): PreviewView? = previewRef?.get()

    private fun notifyUi() {
        uiListener?.invoke()
    }
}
