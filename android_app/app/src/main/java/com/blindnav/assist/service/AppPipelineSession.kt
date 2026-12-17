package com.blindnav.assist.service

import androidx.camera.view.PreviewView
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.FrameImuSample
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.detector.MockObjectDetector
import com.blindnav.assist.pipeline.MockPipelineCoordinator
import com.blindnav.assist.sensor.ImuTelemetry
import com.blindnav.assist.sensor.StepTelemetry
import com.blindnav.assist.sensor.ThermalTelemetry
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.ui.DebugOverlayData
import vn.blindnav.core.Environment
import vn.blindnav.core.FreeSpaceState
import vn.blindnav.core.HazardAlert
import vn.blindnav.core.Mode
import vn.blindnav.core.QualityResult
import vn.blindnav.core.SpatialObject
import vn.blindnav.core.WatchdogState
import java.lang.ref.WeakReference

/**
 * Trạng thái hoạt động của [CameraForegroundService] khi chạy nền trong túi đeo.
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

/** Trạng thái trực tiếp của `BlindNavCoreEngine` (TV4) và 2 nhánh model ML thật trên máy. */
data class OnDeviceRuntimeStatus(
    val engineReady: Boolean = false,
    val debugMockFallbackEnabled: Boolean = false,
    val mode: Mode = Mode.NORMAL,
    val environment: Environment = Environment.OUTDOOR,
    val watchdogState: WatchdogState = WatchdogState.NORMAL,
    val classesLoadedNote: String = "Chưa nạp",
    val calibrationLoadedNote: String = "Chưa nạp",
    val yoloModelNote: String = "Chưa tìm thấy yolo26n_vn12/coco .tflite",
    val depthModelNote: String = "Chưa tìm thấy model Depth .tflite",
    val yoloFps: Double = 0.0,
    val depthFps: Double = 0.0,
    val lastYoloMs: Long = 0L,
    val lastDepthMs: Long = 0L,
    val lastQuality: QualityResult? = null,
    val trackedObjects: List<SpatialObject> = emptyList(),
    val freeSpace: FreeSpaceState = FreeSpaceState.unknown(),
    val lastAlertClassId: Int? = null,
    val lastAlertNs: Long = 0L,
    val lastAlert: HazardAlert? = null,
    val bluetoothWarningActive: Boolean = false,
    val lightHintMessage: String? = null,
    val csvLogPath: String? = null,
    val csvRowCount: Long = 0L
)

/**
 * Phiên dùng chung toàn tiến trình giữa [CameraForegroundService] và [com.blindnav.assist.ui.MainActivity]
 * (TV3 - Final Sprint): quản lý đồng bộ `BlindNavCoreEngine`, cảm biến, trạng thái ML, Overlay và CSV.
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
    var latestStepTelemetry: StepTelemetry = StepTelemetry()
        private set

    @Volatile
    var latestThermalTelemetry: ThermalTelemetry = ThermalTelemetry()
        private set

    @Volatile
    var fgsStatus: ForegroundServiceStatus = ForegroundServiceStatus()
        private set

    @Volatile
    var runtimeStatus: OnDeviceRuntimeStatus = OnDeviceRuntimeStatus()
        private set

    private var previewRef: WeakReference<PreviewView>? = null
    var reloadAudio: (() -> Unit)? = null
    private var previewAttachCallback: ((PreviewView?) -> Unit)? = null
    private var environmentToggleCallback: ((Environment) -> Unit)? = null
    private var reloadModelsCallback: (() -> Unit)? = null
    private var rebuildEngineProfileCallback: ((Float, Float) -> Unit)? = null
    private var uiListener: (() -> Unit)? = null
    private var imuObserver: ((ImuTelemetry) -> Unit)? = null
    private var voiceAnnouncementObserver: ((String) -> Unit)? = null

    fun setUiListener(listener: (() -> Unit)?) {
        uiListener = listener
    }

    fun setImuObserver(observer: ((ImuTelemetry) -> Unit)?) {
        imuObserver = observer
    }

    fun setVoiceAnnouncementObserver(observer: ((String) -> Unit)?) {
        voiceAnnouncementObserver = observer
    }

    fun registerServiceHandlers(
        onPreviewChanged: ((PreviewView?) -> Unit)?,
        onEnvironmentChanged: ((Environment) -> Unit)?,
        onReloadModels: (() -> Unit)?,
        onRebuildEngineProfile: ((Float, Float) -> Unit)?
    ) {
        previewAttachCallback = onPreviewChanged
        environmentToggleCallback = onEnvironmentChanged
        reloadModelsCallback = onReloadModels
        rebuildEngineProfileCallback = onRebuildEngineProfile
    }

    fun clearServiceHandlers() {
        reloadAudio = null
        previewAttachCallback = null
        environmentToggleCallback = null
        reloadModelsCallback = null
        rebuildEngineProfileCallback = null
    }

    @Synchronized
    fun attachPreview(previewView: PreviewView) {
        previewRef = WeakReference(previewView)
        fgsStatus = fgsStatus.copy(isUiForeground = true)
        previewAttachCallback?.invoke(previewView)
        notifyUi()
    }

    @Synchronized
    fun detachPreview() {
        previewRef = null
        fgsStatus = fgsStatus.copy(isUiForeground = false)
        previewAttachCallback?.invoke(null)
        notifyUi()
    }

    fun getAttachedPreview(): PreviewView? = previewRef?.get()

    /** Đổi môi trường `INDOOR ↔ OUTDOOR` (từ phím giảm âm lượng 1s hoặc nút UI). */
    @Synchronized
    fun toggleEnvironment(): Environment {
        val next = if (runtimeStatus.environment == Environment.OUTDOOR) {
            Environment.INDOOR
        } else {
            Environment.OUTDOOR
        }
        setEnvironment(next)
        return next
    }

    @Synchronized
    fun setEnvironment(env: Environment) {
        runtimeStatus = runtimeStatus.copy(environment = env, lightHintMessage = null)
        pipelineCoordinator.setEnvironmentMode(EnvironmentMode.fromCore(env))
        environmentToggleCallback?.invoke(env)
        val msg = if (env == Environment.INDOOR) {
            "Đã chuyển sang chế độ Trong nhà."
        } else {
            "Đã chuyển sang chế độ Ngoài trời."
        }
        voiceAnnouncementObserver?.invoke(msg)
        notifyUi()
    }

    fun announceVoice(message: String) {
        voiceAnnouncementObserver?.invoke(message)
    }

    fun requestReloadModels() {
        reloadModelsCallback?.invoke()
    }

    fun updateUserBodyMetrics(hCamMeters: Float, lStepMeters: Float) {
        rebuildEngineProfileCallback?.invoke(hCamMeters, lStepMeters)
    }

    @Synchronized
    fun setDebugMockFallbackEnabled(enabled: Boolean) {
        runtimeStatus = runtimeStatus.copy(debugMockFallbackEnabled = enabled)
        notifyUi()
    }

    fun updateCameraTelemetry(telemetry: CameraTelemetry) {
        latestCameraTelemetry = telemetry
        notifyUi()
    }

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

    fun updateStepTelemetry(telemetry: StepTelemetry) {
        latestStepTelemetry = telemetry
        notifyUi()
    }

    @Synchronized
    fun updateThermalTelemetry(telemetry: ThermalTelemetry) {
        latestThermalTelemetry = telemetry
        runtimeStatus = runtimeStatus.copy(mode = telemetry.mappedCoreMode)
        notifyUi()
    }

    @Synchronized
    fun updateFgsStatus(transform: (ForegroundServiceStatus) -> ForegroundServiceStatus) {
        fgsStatus = transform(fgsStatus)
        notifyUi()
    }

    @Synchronized
    fun updateRuntimeStatus(transform: (OnDeviceRuntimeStatus) -> OnDeviceRuntimeStatus) {
        runtimeStatus = transform(runtimeStatus)
        notifyUi()
    }

    fun buildOverlayData(): DebugOverlayData {
        val rt = runtimeStatus
        val th = latestThermalTelemetry
        val imu = latestImuTelemetry
        return DebugOverlayData(
            trackedObjects = rt.trackedObjects,
            freeSpace = rt.freeSpace,
            activeAlert = rt.lastAlert?.takeIf { clock.elapsedRealtimeNanos() - rt.lastAlertNs < 1_500_000_000L },
            alertClassId = rt.lastAlertClassId,
            imageAspect = latestCameraTelemetry.let {
                if (it.width == 0 || it.height == 0) 0.75f
                else if (it.rotationDeg % 180 == 0) it.width.toFloat() / it.height
                else it.height.toFloat() / it.width
            },
            mode = rt.mode,
            environment = rt.environment,
            watchdogState = rt.watchdogState,
            yoloFps = rt.yoloFps,
            depthFps = rt.depthFps,
            batteryTempC = th.batteryTempC,
            thermalStatus = th.thermalStatusName,
            pitchDeg = imu.filteredPitchDeg,
            isMockFallback = rt.debugMockFallbackEnabled
        )
    }

    private fun notifyUi() {
        uiListener?.invoke()
    }
}
