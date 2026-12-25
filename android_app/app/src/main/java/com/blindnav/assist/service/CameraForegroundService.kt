package com.blindnav.assist.service

import android.Manifest
import com.blindnav.assist.ml.validDepth
import java.util.concurrent.RejectedExecutionException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.camera.core.ImageProxy
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.blindnav.assist.camera.CameraFpsTracker
import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.camera.CameraXController
import com.blindnav.assist.contract.FrameImageMeta
import com.blindnav.assist.feedback.AudioFeedbackController
import com.blindnav.assist.feedback.HapticFeedbackController
import com.blindnav.assist.ml.DepthLiteRtEstimator
import com.blindnav.assist.ml.FpsBudgetController
import com.blindnav.assist.ml.LoadedTeamConfigs
import com.blindnav.assist.ml.TeamConfigLoader
import com.blindnav.assist.ml.Yolo26nLiteRtDetector
import com.blindnav.assist.ml.YuvFrameConverter
import com.blindnav.assist.onboarding.OnboardingPreferences
import com.blindnav.assist.sensor.AmbientLightHintController
import com.blindnav.assist.sensor.ImuSensorController
import com.blindnav.assist.sensor.StepSensorController
import com.blindnav.assist.sensor.ThermalMonitorController
import com.blindnav.assist.telemetry.TelemetryCsvFormatter
import com.blindnav.assist.telemetry.TelemetryCsvLogger
import com.blindnav.assist.ui.MainActivity
import vn.blindnav.core.AlertLevel
import vn.blindnav.core.BlindNavCoreEngine
import vn.blindnav.core.EngineConfig
import vn.blindnav.core.EngineOutput
import vn.blindnav.core.Environment
import vn.blindnav.core.FreeSpaceConfig
import vn.blindnav.core.HazardAlert
import vn.blindnav.core.Mode
import vn.blindnav.core.RawDetection
import vn.blindnav.core.RiskConfig
import vn.blindnav.core.SchedulerConfig
import vn.blindnav.core.WatchdogConfig
import vn.blindnav.core.WatchdogState
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground Service trung tâm của APK Final (TV3 - Final Sprint).
 *
 * Chạy 100% On-Device kể cả khi tắt màn hình / bỏ điện thoại vào túi đeo ngực:
 * `CameraX (30 FPS 1x YUV)` -> `BlindNavCoreEngine.onCameraFrame (QualityGate)`
 *   -> song song `[YOLO VN-12 (15–20 FPS) || Depth LiteRT (5–8 FPS)]`
 *   -> `BlindNavCoreEngine` (ByteTrack + Fusion + Kalman2D + FreeSpace + StepMemory + Risk + Watchdog)
 *   -> `HapticFeedbackController` + `AudioFeedbackController (SoundPool)` + `TelemetryCsvLogger`.
 */
class CameraForegroundService : LifecycleService() {

    private var cameraXController: CameraXController? = null
    private var imuSensorController: ImuSensorController? = null
    private var stepSensorController: StepSensorController? = null
    private var thermalMonitorController: ThermalMonitorController? = null
    private var ambientLightHintController: AmbientLightHintController? = null
    private var audioFeedbackController: AudioFeedbackController? = null
    private var hapticFeedbackController: HapticFeedbackController? = null
    private var csvLogger: TelemetryCsvLogger? = null

    @Volatile
    private var coreEngine: BlindNavCoreEngine? = null

    @Volatile
    private var loadedConfigs: LoadedTeamConfigs? = null

    @Volatile
    private var yoloDetector: Yolo26nLiteRtDetector? = null

    @Volatile
    private var depthEstimator: DepthLiteRtEstimator? = null

    private var yoloExecutor: ExecutorService? = null
    private var depthExecutor: ExecutorService? = null
    private var watchdogScheduler: ScheduledExecutorService? = null

    private val isServiceDestroyed = AtomicBoolean()
    private val decisions = Any()
    private val nearVehicle = NearVehicle()
    @Volatile private var noDepthFile = false
    @Volatile private var cameraHeight = 1.25
    @Volatile private var currentHCamM: Float = 1.25f
    @Volatile private var currentLStepM: Float = 0.70f
    @Volatile private var cpuFallbackEngineActive: Boolean = false
    private var imuWasStale: Boolean? = null

    private fun submit(worker: ExecutorService?, busy: AtomicBoolean, task: () -> Unit) {
        if (worker == null || isServiceDestroyed.get()) {
            busy.set(false)
            return
        }
        try {
            worker.execute {
                try {
                    if (!isServiceDestroyed.get()) task()
                } finally {
                    busy.set(false)
                }
            }
        } catch (ex: RejectedExecutionException) {
            busy.set(false)
            if (!isServiceDestroyed.get()) throw ex
        }
    }

    private val yoloBusy = AtomicBoolean(false)
    private val depthBusy = AtomicBoolean(false)
    private val frameIdCounter = AtomicLong(0L)

    @Volatile
    private var lastYoloDispatchNs: Long = -1L

    @Volatile
    private var lastDepthDispatchNs: Long = -1L

    private val yoloFpsTracker = CameraFpsTracker(windowSize = 20)
    private val depthFpsTracker = CameraFpsTracker(windowSize = 15)

    private var lastHeartbeatLogNs: Long = 0L
    private var lastPeriodicCsvNs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return when (intent?.action) {
            ACTION_STOP -> {
                Log.d(TAG, "[FGS_FINAL] Nhận lệnh dừng Foreground Service")
                stopServiceCleanly()
                START_NOT_STICKY
            }

            else -> {
                startOnDeviceRuntime()
                START_STICKY
            }
        }
    }

    private fun startOnDeviceRuntime() {
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPerm) {
            val msg = "Thiếu quyền CAMERA — không thể khởi chạy CameraForegroundService."
            Log.e(TAG, "[FGS_FINAL] $msg")
            AppPipelineSession.updateFgsStatus { it.copy(isRunning = false, lastError = msg) }
            stopSelf()
            return
        }

        try {
            val notification = buildNotification("Hệ thống hỗ trợ di chuyển đang chạy nền (On-Device)")
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
        } catch (ex: Exception) {
            val msg = "Không thể gọi startForeground(camera): ${ex.message}"
            Log.e(TAG, "[FGS_FINAL] $msg", ex)
            AppPipelineSession.updateFgsStatus { it.copy(isRunning = false, lastError = msg) }
            stopSelf()
            return
        }

        if (cameraXController != null) {
            Log.d(TAG, "[FGS_FINAL] Service đã chạy sẵn — bỏ qua khởi tạo trùng")
            return
        }

        // 1. Khởi tạo phản hồi không cần nhìn (SoundPool + Haptic) & CSV Telemetry Logger
        val audio = AudioFeedbackController(applicationContext)
        val haptic = HapticFeedbackController(applicationContext)
        val logger = TelemetryCsvLogger(applicationContext)
        val csvFile = logger.startSession()
        audioFeedbackController = audio
        AppPipelineSession.reloadAudio = { audio.preloadAllClips() }
        hapticFeedbackController = haptic
        csvLogger = logger

        val btConnected = audio.isBluetoothAudioConnected()
        if (btConnected) {
            AppPipelineSession.announceVoice(
                "Cảnh báo: đang kết nối tai nghe Bluetooth có thể gây trễ cảnh báo. Khuyến nghị dùng loa ngoài hoặc tai nghe có dây."
            )
        }

        // 2. Khởi tạo BlindNavCoreEngine (TV4) từ classes.yaml (TV1) + device_calibration.json (TV2) + hồ sơ Onboarding
        val configs = TeamConfigLoader.load(applicationContext)
        loadedConfigs = configs
        val bodyProfile = OnboardingPreferences(applicationContext).loadBodyProfile()
        rebuildCoreEngine(
            configs = configs,
            hCamM = bodyProfile.hCamMeters.toFloat(),
            lStepM = bodyProfile.lStepMeters.toFloat()
        )

        // 3. Khởi tạo 2 luồng ML song song & nạp model thật từ /files/models/ hoặc assets/models/
        yoloExecutor = Executors.newSingleThreadExecutor { Thread(it, "YoloInferenceThread") }
        depthExecutor = Executors.newSingleThreadExecutor { Thread(it, "DepthInferenceThread") }
        loadOnDeviceModelsAsync()

        AppPipelineSession.updateRuntimeStatus {
            it.copy(
                engineReady = true,
                classesLoadedNote = configs.classesSource,
                calibrationLoadedNote = configs.calibrationSource,
                bluetoothWarningActive = btConnected,
                csvLogPath = csvFile?.absolutePath,
                csvRowCount = 0L
            )
        }

        // 4. Khởi tạo cảm biến IMU (Gait LPF + yaw), Bước chân (Step), Nhiệt (Thermal), Ánh sáng (Light hint)
        imuSensorController = ImuSensorController(
            context = this,
            clock = AppPipelineSession.clock,
            onImuUpdated = { imu -> AppPipelineSession.updateImuTelemetry(imu) }
        ).also { it.start() }

        stepSensorController = StepSensorController(
            context = this,
            clock = AppPipelineSession.clock,
            onStepDetected = { tsNs, stepTelemetry ->
                AppPipelineSession.updateStepTelemetry(stepTelemetry)
                val yawDeg = AppPipelineSession.latestImuTelemetry.yawDeg.toFloat()
                coreEngine?.onStepDetected(tsNs, yawDeg)
            }
        ).also { it.start() }

        thermalMonitorController = ThermalMonitorController(
            context = this,
            onThermalChanged = { thermal ->
                AppPipelineSession.updateThermalTelemetry(thermal)
                coreEngine?.onThermalModeChanged(effectiveWatchdogMode(thermal.mappedCoreMode))
            }
        ).also { it.start() }

        ambientLightHintController = AmbientLightHintController(
            context = this,
            clock = AppPipelineSession.clock,
            currentEnvironmentProvider = { AppPipelineSession.runtimeStatus.environment },
            onHintSuggested = { _, _, hintMsg ->
                AppPipelineSession.updateRuntimeStatus { it.copy(lightHintMessage = hintMsg) }
                AppPipelineSession.announceVoice(hintMsg)
            }
        ).also { it.start() }

        // 5. Khởi chạy Watchdog ticker 100 ms (bắt lỗi treo T_WD_STALL = 500 ms, dữ liệu cũ T_STALE, che lens/tối/nghiêng)
        watchdogScheduler = Executors.newSingleThreadScheduledExecutor { Thread(it, "WatchdogTickerThread") }
        watchdogScheduler?.scheduleWithFixedDelay(
            {
                try {
                    val nowNs = AppPipelineSession.clock.elapsedRealtimeNanos()
                    val stale = AppPipelineSession.latestImuTelemetry.isStale(nowNs)
                    if (imuWasStale != stale) {
                        imuWasStale = stale
                        if (stale) Log.w(TAG, "[IMU_STALE] Không có mẫu IMU mới trong 1 giây")
                        else Log.i(TAG, "[IMU] Đã có mẫu mới")
                    }
                    synchronized(decisions) {
                        if (isServiceDestroyed.get()) return@scheduleWithFixedDelay
                        val engine = coreEngine ?: return@scheduleWithFixedDelay
                        val alert = engine.onWatchdogTick(nowNs)
                        val wdState = engine.watchdogState
                        AppPipelineSession.updateRuntimeStatus { current ->
                            val prevAlert = current.lastAlert
                            val clearFailSafeBanner = prevAlert?.level == AlertLevel.FAIL_SAFE && wdState == WatchdogState.NORMAL
                            current.copy(
                                watchdogState = wdState,
                                lastAlert = if (clearFailSafeBanner) null else prevAlert,
                                lastAlertClassId = if (clearFailSafeBanner) null else current.lastAlertClassId
                            )
                        }
                        if (alert != null) handleAlert(alert, interruptCurrent = true)
                    }
                } catch (ex: Throwable) {
                    Log.w(TAG, "[WATCHDOG] Tick error: ${ex.message}")
                }
            },
            250L,
            WATCHDOG_TICK_MS,
            TimeUnit.MILLISECONDS
        )

        // 6. Khởi chạy CameraX gắn vào LifecycleService
        AppPipelineSession.updateFgsStatus {
            it.copy(
                isRunning = true,
                totalFgsFrames = 0L,
                backgroundFrames = 0L,
                lastError = null
            )
        }
        AppPipelineSession.pipelineCoordinator.startCameraXMode()

        val controller = CameraXController(
            context = this,
            clock = AppPipelineSession.clock,
            onFrameReady = { imageProxy, meta, timestampNs, telemetry ->
                onCameraFrameArrived(imageProxy, meta, timestampNs, telemetry)
            },
            onStatusChanged = { telemetry ->
                AppPipelineSession.updateCameraTelemetry(telemetry)
                if (telemetry.status == CameraStatus.ERROR) {
                    AppPipelineSession.updateFgsStatus { it.copy(lastError = telemetry.errorMessage) }
                }
            }
        )
        cameraXController = controller

        controller.start(
            lifecycleOwner = this,
            previewView = AppPipelineSession.getAttachedPreview(),
            resetMetrics = true
        )

        AppPipelineSession.registerServiceHandlers(
            onPreviewChanged = { previewView -> controller.updatePreview(previewView) },
            onEnvironmentChanged = { env ->
                coreEngine?.onEnvironmentChanged(env)
                depthEstimator?.let { estimator ->
                    estimator.setEnvironment(env)
                    AppPipelineSession.updateRuntimeStatus { it.copy(depthModelNote = estimator.activeModelSummary()) }
                }
                Log.d(TAG, "[FGS_FINAL] Switched Environment -> $env")
            },
            onReloadModels = { loadOnDeviceModelsAsync() },
            onRebuildEngineProfile = { hCam, lStep ->
                loadedConfigs?.let { rebuildCoreEngine(it, hCam, lStep) }
            }
        )

        Log.d(TAG, "[FGS_FINAL] Started full on-device pipeline (BlindNavCoreEngine + CameraX + IMU + Step + Thermal + SoundPool + Haptic + CSV)")
    }

    private fun isRunningOnEmulator(): Boolean {
        return listOf(Build.FINGERPRINT, Build.HARDWARE, Build.PRODUCT).any { value ->
            listOf("generic", "emulator", "ranchu", "goldfish", "sdk_gphone").any {
                value.contains(it, ignoreCase = true)
            }
        }
    }

    /**
     * Trên điện thoại thật giữ đúng Mode nhiệt thực tế (NORMAL T_STALE = 450 ms).
     * Riêng trên Android Emulator chạy CPU (không có GPU Delegate) nâng sàn Watchdog lên SEVERE
     * (T_STALE = 750 ms) để Depth CPU không bị báo lỗi STALE giả làm ngắt cảnh báo vật cản gần.
     */
    private fun effectiveWatchdogMode(thermalMode: Mode): Mode {
        return if (isRunningOnEmulator()) Mode.SEVERE else thermalMode
    }

    private fun rebuildCoreEngine(
        configs: LoadedTeamConfigs,
        hCamM: Float,
        lStepM: Float,
        cpuFallback: Boolean = cpuFallbackEngineActive
    ) {
        currentHCamM = hCamM
        currentLStepM = lStepM
        cpuFallbackEngineActive = cpuFallback
        val mode = effectiveWatchdogMode(AppPipelineSession.latestThermalTelemetry.mappedCoreMode)
        val env = AppPipelineSession.runtimeStatus.environment
        cameraHeight = hCamM.coerceAtLeast(0.5f).toDouble()
        val intr = configs.calibration.intrinsics
        val riskConfig = RiskConfig(
            lateralPerU = intr.width / intr.fx,
            guideStaticCenterObstacle = true
        )
        // Depth map thật 384x384 với hệ số affine tạm (PROVISIONAL) dễ gây HỤT giả trên đường phẳng và H3 giả vào trời/cây.
        // Tạm tắt Depth drop-off & head-hazard ở tầng app (ổ gà thật đã do YOLO VN-12 đảm nhận) để 3 ô TRÁI/GIỮA/PHẢI sạch sẽ và chỉ dẫn né hoạt động ổn định.
        val freeSpaceConfig = FreeSpaceConfig(
            minPixels = 36,
            dropoffMinPixels = 90,
            enableDropoffDetection = false,
            enableHeadHazardDetection = false
        )
        val schedulerConfig = SchedulerConfig(
            highCooldownMs = 3_500L,
            criticalCooldownMs = 2_500L
        )
        val engineConfig = if (cpuFallback) {
            EngineConfig(
                watchdog = WatchdogConfig(minStaleMs = CPU_FALLBACK_MIN_STALE_MS),
                freeSpace = freeSpaceConfig,
                risk = riskConfig,
                scheduler = schedulerConfig,
                depthMatchToleranceMs = CPU_FALLBACK_DEPTH_MATCH_MS
            )
        } else {
            EngineConfig(
                freeSpace = freeSpaceConfig,
                risk = riskConfig,
                scheduler = schedulerConfig,
                depthMatchToleranceMs = GPU_DEPTH_MATCH_MS
            )
        }
        coreEngine = BlindNavCoreEngine(
            calibration = configs.calibration,
            classRegistry = configs.classRegistry,
            hCamM = hCamM.coerceAtLeast(0.5f),
            lStepM = lStepM.coerceAtLeast(0.3f),
            config = engineConfig,
            initialMode = mode,
            initialEnvironment = env
        )
        Log.d(
            TAG,
            "[FGS_FINAL] BlindNavCoreEngine initialized (hCam=${"%.3f".format(hCamM)}m, lStep=${"%.3f".format(lStepM)}m, mode=$mode, env=$env, cpuFallback=$cpuFallback)"
        )
    }

    private fun refreshEngineForActiveDelegates() {
        val configs = loadedConfigs ?: return
        val needCpuFallback = (yoloDetector?.fellBackToCpu == true) || (depthEstimator?.isUsingCpuFallback == true)
        synchronized(decisions) {
            if (isServiceDestroyed.get()) return
            if (needCpuFallback != cpuFallbackEngineActive) {
                rebuildCoreEngine(configs, currentHCamM, currentLStepM, cpuFallback = needCpuFallback)
            }
        }
    }

    private fun loadOnDeviceModelsAsync() {
        if (isServiceDestroyed.get()) return
        noDepthFile = false
        val registry = loadedConfigs?.classRegistry ?: TeamConfigLoader.defaultVn12Registry()
        yoloExecutor?.execute {
            if (isServiceDestroyed.get()) return@execute
            yoloDetector?.close()
            yoloDetector = null
            val det = Yolo26nLiteRtDetector.tryCreateFromDevice(applicationContext, registry, AppPipelineSession.clock)
            if (isServiceDestroyed.get()) {
                det?.close()
                return@execute
            }
            yoloDetector = det
            val note = det?.detectorName ?: "Chưa có file yolo26n_vn12/coco .tflite trong /files/models/"
            AppPipelineSession.updateRuntimeStatus { it.copy(yoloModelNote = note) }
            refreshEngineForActiveDelegates()
            Log.d(TAG, "[MODELS] YOLO -> $note")
        }
        depthExecutor?.execute {
            if (isServiceDestroyed.get()) return@execute
            depthEstimator?.close()
            depthEstimator = null
            var missing = false
            val dep = DepthLiteRtEstimator.tryCreateFromDevice(applicationContext, AppPipelineSession.clock) {
                missing = true
            }
            if (isServiceDestroyed.get()) {
                dep?.close()
                return@execute
            }
            depthEstimator = dep
            dep?.setEnvironment(AppPipelineSession.runtimeStatus.environment)
            noDepthFile = missing
            val note = dep?.activeModelSummary() ?: if (missing) "Thiếu Depth .tflite • Xe gần theo YOLO/hình học" else "Lỗi nạp Depth"
            AppPipelineSession.updateRuntimeStatus { it.copy(depthModelNote = note) }
            refreshEngineForActiveDelegates()
            Log.d(TAG, "[MODELS] Depth -> $note")
        }
    }

    private fun onCameraFrameArrived(
        imageProxy: ImageProxy,
        meta: FrameImageMeta,
        timestampNs: Long,
        telemetry: CameraTelemetry
    ) {
        if (isServiceDestroyed.get()) return
        val frameId = frameIdCounter.getAndIncrement()
        AppPipelineSession.updateCameraTelemetry(telemetry)
        handleFrameHeartbeat(frameId, timestampNs, telemetry)

        val engine = coreEngine
        val imu = AppPipelineSession.latestImuTelemetry
        val pitchDeg = imu.filteredPitchDeg.toFloat()
        val rollDeg = imu.filteredRollDeg.toFloat()

        // 1. Trích xuất kênh Y và đưa qua QualityGate của BlindNavCoreEngine (TV4)
        val (yPlane, yRowStride) = YuvFrameConverter.extractYPlane(imageProxy)
        val quality = engine?.onCameraFrame(
            frameId = frameId,
            tsNs = timestampNs,
            yPlane = yPlane,
            w = imageProxy.width,
            h = imageProxy.height,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
            rowStride = yRowStride
        )

        if (quality != null) {
            AppPipelineSession.updateRuntimeStatus {
                it.copy(
                    lastQuality = quality,
                    watchdogState = engine.watchdogState
                )
            }
            if (!quality.passed) {
                return
            }
        }

        // 2. Chế độ Debug Mock phụ (chỉ chạy khi người dùng chủ động bật nút Debug Mock, mặc định TẮT)
        if (AppPipelineSession.runtimeStatus.debugMockFallbackEnabled) {
            val mockSnap = AppPipelineSession.pipelineCoordinator.processCameraFrame(meta, timestampNs)
            if (engine != null) {
                val rawBoxes = mockSnap.detectionFrame.objects.map { obj ->
                    RawDetection(obj.classId, obj.confidence, obj.bbox.xMin, obj.bbox.yMin, obj.bbox.xMax, obj.bbox.yMax)
                }
                synchronized(decisions) {
                    if (isServiceDestroyed.get()) return
                    handleEngineOutput(engine.onDetections(frameId, timestampNs, rawBoxes))
                    val syntheticDepth = FloatArray(32 * 32) { 2.5f }
                    handleEngineOutput(engine.onDepthMap(frameId, timestampNs, syntheticDepth, 32, 32, 12L))
                }
            }
            return
        }

        // 3. Chế độ On-Device THẬT: chạy song song YOLO (15–20 FPS) || Depth (5–8 FPS) theo ngân sách nhiệt
        val mode = AppPipelineSession.latestThermalTelemetry.mappedCoreMode
        val budget = FpsBudgetController.budgetFor(mode)

        val env = AppPipelineSession.runtimeStatus.environment

        val canRunYolo = yoloDetector != null &&
            !yoloBusy.get() &&
            FpsBudgetController.shouldDispatch(timestampNs, lastYoloDispatchNs, budget.yoloMinIntervalNs)

        val canRunDepth = depthEstimator != null &&
            !depthBusy.get() &&
            FpsBudgetController.shouldDispatch(timestampNs, lastDepthDispatchNs, budget.depthMinIntervalNs)

        if (!canRunYolo && !canRunDepth) {
            return
        }

        val yuvSnapshot = YuvFrameConverter.createSnapshot(frameId, timestampNs, imageProxy, yPlane, yRowStride)

        if (canRunYolo && yoloBusy.compareAndSet(false, true)) {
            lastYoloDispatchNs = timestampNs
            submit(yoloExecutor, yoloBusy) {
                try {
                    val result = yoloDetector?.detectRawFromYuv(yuvSnapshot) ?: return@submit
                    val fps = yoloFpsTracker.onFrame(AppPipelineSession.clock.elapsedRealtimeNanos())
                    AppPipelineSession.updateRuntimeStatus {
                        it.copy(yoloFps = fps, lastYoloMs = result.inferMs)
                    }
                    synchronized(decisions) {
                        if (isServiceDestroyed.get() || engine == null || engine !== coreEngine) return@submit
                        val out = engine.onDetections(frameId, timestampNs, result.rawDetections)
                        handleEngineOutput(out)
                        if (out.alert == null && out.watchdogState != WatchdogState.FAIL_SAFE) {
                            val now = AppPipelineSession.clock.elapsedRealtimeNanos()
                            val intr = loadedConfigs?.calibration?.intrinsics ?: return@submit
                            val pitch = imu.filteredPitchDeg.takeUnless { imu.isStale(now) }
                            nearVehicle.evaluate(result.rawDetections, frameId, now, intr, cameraHeight, pitch)
                                ?.let { handleAlert(it.alert, true, it.classId) }
                        }
                    }
                } catch (ex: Throwable) {
                    Log.e(TAG, "[YOLO] Lỗi suy luận khung $frameId", ex)
                }
            }
        }

        if (canRunDepth && depthBusy.compareAndSet(false, true)) {
            lastDepthDispatchNs = timestampNs
            submit(depthExecutor, depthBusy) {
                try {
                    val result = depthEstimator?.estimateDepthMap(yuvSnapshot)
                    if (result != null) {
                        val calib = loadedConfigs?.calibration ?: return@submit
                        if (!validDepth(result.depthMap, result.width, result.height, calib, env, imu.filteredPitchDeg)) {
                            Log.w(TAG, "[DEPTH_INVALID] frame=$frameId model=${result.modelName}")
                            return@submit
                        }
                        val fps = depthFpsTracker.onFrame(AppPipelineSession.clock.elapsedRealtimeNanos())
                        AppPipelineSession.updateRuntimeStatus {
                            it.copy(depthFps = fps, lastDepthMs = result.inferMs)
                        }
                        synchronized(decisions) {
                            if (isServiceDestroyed.get() || engine == null || engine !== coreEngine ||
                                env != AppPipelineSession.runtimeStatus.environment) return@submit
                            val out = engine.onDepthMap(
                                frameId = frameId,
                                tsNs = timestampNs,
                                depthMap = result.depthMap,
                                w = result.width,
                                h = result.height,
                                inferMs = result.inferMs
                            )
                            handleEngineOutput(out)
                        }
                    }
                } catch (ex: Throwable) {
                    Log.e(TAG, "[DEPTH] Lỗi suy luận khung $frameId", ex)
                }
            }
        }
    }

    private fun handleEngineOutput(output: EngineOutput) {
        AppPipelineSession.updateRuntimeStatus {
            it.copy(
                trackedObjects = output.trackedObjects,
                freeSpace = output.freeSpace,
                watchdogState = output.watchdogState
            )
        }
        val alert = output.alert ?: return
        val classId = alert.sourceTrackId?.let { id ->
            output.trackedObjects.firstOrNull { it.trackId == id }?.classId
        }
        handleAlert(alert, output.interruptCurrent, classId)
    }

    private fun handleAlert(alert: HazardAlert, interruptCurrent: Boolean, classId: Int? = null) {
        if (isServiceDestroyed.get()) return
        hapticFeedbackController?.play(alert.hapticPattern, interruptCurrent = interruptCurrent)
        audioFeedbackController?.playAlert(alert, interruptCurrent = interruptCurrent, classId = classId)

        val btNow = audioFeedbackController?.isBluetoothAudioConnected() ?: false
        AppPipelineSession.updateRuntimeStatus {
            it.copy(
                lastAlert = alert,
                lastAlertClassId = classId,
                lastAlertNs = AppPipelineSession.clock.elapsedRealtimeNanos(),
                bluetoothWarningActive = btNow
            )
        }
        writeCsvRow(frameId = alert.frameId ?: -1L, timestampNs = alert.timestampNs, alert = alert)
        Log.d(
            TAG,
            "[ALERT] level=${alert.level} | classId=$classId | type=${alert.hazardType} | dir=${alert.direction} | " +
                "clip=${com.blindnav.assist.feedback.AlertClipSelector.selectClip(alert, classId)} | haptic=${alert.hapticPattern} | d=${alert.distanceM} | fault=${alert.faultReason}"
        )
    }

    private fun writeCsvRow(frameId: Long, timestampNs: Long, alert: HazardAlert?) {
        val logger = csvLogger ?: return
        val rt = AppPipelineSession.runtimeStatus
        val thermal = thermalMonitorController?.getCurrent() ?: AppPipelineSession.latestThermalTelemetry
        val row = TelemetryCsvFormatter.fromAlert(
            timestampNs = timestampNs,
            frameId = frameId,
            mode = rt.mode,
            environment = rt.environment,
            yoloFps = rt.yoloFps,
            depthFps = rt.depthFps,
            yoloMs = rt.lastYoloMs.toDouble(),
            depthMs = rt.lastDepthMs.toDouble(),
            batteryTempC = thermal.batteryTempC,
            thermalStatus = thermal.thermalStatusName,
            watchdogState = rt.watchdogState,
            alert = alert
        )
        logger.logRow(row)
        AppPipelineSession.updateRuntimeStatus { it.copy(csvRowCount = logger.getRowCount()) }
    }

    private fun handleFrameHeartbeat(frameId: Long, timestampNs: Long, telemetry: CameraTelemetry) {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenInteractive = powerManager?.isInteractive ?: true

        var totalFrames = 0L
        var bgFrames = 0L
        var isUiFg = true
        AppPipelineSession.updateFgsStatus { current ->
            val nextTotal = current.totalFgsFrames + 1L
            val nextBg = if (!current.isUiForeground || !screenInteractive) {
                current.backgroundFrames + 1L
            } else {
                current.backgroundFrames
            }
            totalFrames = nextTotal
            bgFrames = nextBg
            isUiFg = current.isUiForeground
            current.copy(
                isRunning = true,
                screenInteractive = screenInteractive,
                totalFgsFrames = nextTotal,
                backgroundFrames = nextBg,
                lastHeartbeatNs = timestampNs
            )
        }

        // Ghi CSV định kỳ mỗi ~1 giây (kể cả khi không có Alert) phục vụ test chạy bền 45 phút của TV4.
        if (lastPeriodicCsvNs == 0L || timestampNs - lastPeriodicCsvNs >= HEARTBEAT_INTERVAL_NS) {
            lastPeriodicCsvNs = timestampNs
            writeCsvRow(frameId = frameId, timestampNs = timestampNs, alert = null)
        }

        if (lastHeartbeatLogNs == 0L || timestampNs - lastHeartbeatLogNs >= HEARTBEAT_INTERVAL_NS) {
            lastHeartbeatLogNs = timestampNs
            val imu = AppPipelineSession.latestImuTelemetry
            val rt = AppPipelineSession.runtimeStatus
            Log.d(
                TAG,
                String.format(
                    Locale.US,
                    "[FGS_CAMERA] alive=true | uiFg=%s | screenOn=%s | frames=%d (bg=%d) | camFps=%.1f | " +
                        "yoloFps=%.1f | depthFps=%.1f | wd=%s | mode=%s | env=%s | pitch=%.1f° | csvRows=%d",
                    isUiFg,
                    screenInteractive,
                    totalFrames,
                    bgFrames,
                    telemetry.fps,
                    rt.yoloFps,
                    rt.depthFps,
                    rt.watchdogState.name,
                    rt.mode.name,
                    rt.environment.name,
                    imu.filteredPitchDeg,
                    rt.csvRowCount
                )
            )
        }
    }

    private fun stopServiceCleanly() {
        releaseAllResources()
        AppPipelineSession.pipelineCoordinator.pause()
        AppPipelineSession.updateFgsStatus { it.copy(isRunning = false) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseAllResources() {
        if (!isServiceDestroyed.compareAndSet(false, true)) return
        AppPipelineSession.clearServiceHandlers()
        watchdogScheduler?.shutdownNow()
        watchdogScheduler = null

        imuSensorController?.stop()
        imuSensorController = null
        stepSensorController?.stop()
        stepSensorController = null
        thermalMonitorController?.stop()
        thermalMonitorController = null
        ambientLightHintController?.stop()
        ambientLightHintController = null

        cameraXController?.release()
        cameraXController = null

        yoloExecutor?.apply {
            execute {
                yoloDetector?.close()
                yoloDetector = null
            }
            shutdown()
        }
        depthExecutor?.apply {
            execute {
                depthEstimator?.close()
                depthEstimator = null
            }
            shutdown()
        }
        synchronized(decisions) {
            audioFeedbackController?.release()
            audioFeedbackController = null
            hapticFeedbackController?.cancel()
            hapticFeedbackController = null
            csvLogger?.close()
            csvLogger = null
        }
    }

    override fun onDestroy() {
        releaseAllResources()
        AppPipelineSession.updateFgsStatus { it.copy(isRunning = false) }
        Log.d(TAG, "[FGS_FINAL] CameraForegroundService destroyed")
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "BlindNav Assist Foreground Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Duy trì thu hình CameraX, cảm biến và cảnh báo an toàn khi điện thoại nằm trong túi đeo ngực."
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CameraForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("BlindNav Assist — Đang bảo vệ di chuyển")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Dừng", stopPending)
            .build()
    }

    companion object {
        private const val TAG = "BlindNavFgsCamera"
        private const val CHANNEL_ID = "blindnav_camera_fgs"
        private const val NOTIFICATION_ID = 1001
        private const val HEARTBEAT_INTERVAL_NS = 1_000_000_000L
        private const val WATCHDOG_TICK_MS = 100L
        private const val GPU_DEPTH_MATCH_MS = 200L
        private const val CPU_FALLBACK_MIN_STALE_MS = 2_000L
        private const val CPU_FALLBACK_DEPTH_MATCH_MS = 500L

        const val ACTION_START = "com.blindnav.assist.action.START_CAMERA_FGS"
        const val ACTION_STOP = "com.blindnav.assist.action.STOP_CAMERA_FGS"

        fun start(context: Context) {
            val intent = Intent(context, CameraForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CameraForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
