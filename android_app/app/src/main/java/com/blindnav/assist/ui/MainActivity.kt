

package com.blindnav.assist.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.blindnav.assist.benchmark.LiteRtNpuSpikeRunner
import com.blindnav.assist.benchmark.NpuSpikeRunReport
import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.databinding.ActivityMainBinding
import com.blindnav.assist.feedback.AudioFeedbackController
import com.blindnav.assist.feedback.HapticFeedbackController
import com.blindnav.assist.feedback.SoundClipKey
import com.blindnav.assist.ml.YoloBenchmarkReport
import com.blindnav.assist.ml.YoloBenchmarkRunner
import com.blindnav.assist.onboarding.VoiceHeightParser
import com.blindnav.assist.onboarding.VoiceOnboardingController
import com.blindnav.assist.sensor.ImuSensorController
import com.blindnav.assist.sensor.VolumeKeyModeToggle
import com.blindnav.assist.service.AppPipelineSession
import com.blindnav.assist.service.CameraForegroundService
import vn.blindnav.core.HapticPattern
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Màn hình chính của **APK Final** (TV3 - Final Sprint):
 * - Hiển thị `PreviewView` + `DebugOverlayView` (BBox, nhãn VN-12, `d_horiz`, hành lang Trái/Giữa/Phải, HUD).
 * - Hỗ trợ nút **"Màn hình tối bỏ túi"** (tắt preview/làm tối màn hình khi đặt máy trong túi đeo ngực).
 * - Bắt sự kiện giữ phím giảm âm lượng (`KEYCODE_VOLUME_DOWN`) **1 giây** đổi `INDOOR ↔ OUTDOOR`.
 * - Chạy mặc định ở chế độ **On-Device thật** với `BlindNavCoreEngine` (TV4), không bật MOCK mặc định.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var npuSpikeRunner: LiteRtNpuSpikeRunner
    private lateinit var yoloBenchmarkRunner: YoloBenchmarkRunner
    private lateinit var voiceOnboarding: VoiceOnboardingController
    private lateinit var previewAudioController: AudioFeedbackController
    private lateinit var previewHapticController: HapticFeedbackController

    private val volumeKeyToggle = VolumeKeyModeToggle(holdDurationMs = VolumeKeyModeToggle.DEFAULT_HOLD_MS)
    private var uiFallbackImuController: ImuSensorController? = null

    private val benchmarkExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LiteRtBenchmarkThread")
    }

    @Volatile
    private var npuSpikeRunning: Boolean = false

    @Volatile
    private var lastNpuSpikeReport: NpuSpikeRunReport? = null

    @Volatile
    private var yoloBenchRunning: Boolean = false

    @Volatile
    private var lastYoloBenchReport: YoloBenchmarkReport? = null

    @Volatile
    private var pocketDarkMode: Boolean = false

    @Volatile
    private var soundClipNote: String = "Đã nạp 7 clip ≤300ms (res/raw/)"

    @Volatile
    private var lastUiRenderNs: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true || hasCameraPermission()
        if (cameraGranted) {
            startForegroundRuntime()
        } else {
            AppPipelineSession.updateCameraTelemetry(
                CameraTelemetry(
                    status = CameraStatus.PERMISSION_REQUIRED,
                    errorMessage = "Chưa có quyền CAMERA — không thể khởi động hệ thống dẫn đường."
                )
            )
            ensureFallbackImuActive()
            renderState()
        }
    }

    private val voiceHeightLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            if (!matches.isNullOrEmpty()) {
                val ok = voiceOnboarding.handleSpokenHeightResult(matches)
                if (ok) {
                    syncHeightAndNotifyCoreEngine()
                }
                renderState()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        val cameraFrame = binding.previewView.parent as View
        val density = resources.displayMetrics.density
        val normalCameraDp = (resources.configuration.screenHeightDp - 325).coerceIn(260, 400)
        val compactCameraDp = (resources.configuration.screenHeightDp * 0.36f).toInt().coerceIn(230, 310)
        cameraFrame.layoutParams = cameraFrame.layoutParams.apply {
            height = (normalCameraDp * density).toInt()
        }
        binding.btnDetails.setOnClickListener {
            val expand = binding.details.visibility != View.VISIBLE
            binding.details.visibility = if (expand) View.VISIBLE else View.GONE
            binding.btnDetails.text = if (expand) "Ẩn thông số chi tiết" else "Hiện thông số chi tiết"
            val targetDp = if (expand) compactCameraDp else normalCameraDp
            cameraFrame.layoutParams = cameraFrame.layoutParams.apply {
                height = (targetDp * density).toInt()
            }
            binding.bottomScrollView.post {
                if (expand) {
                    binding.bottomScrollView.smoothScrollTo(0, binding.details.top)
                } else {
                    binding.bottomScrollView.smoothScrollTo(0, 0)
                }
            }
        }

        npuSpikeRunner = LiteRtNpuSpikeRunner(applicationContext, AppPipelineSession.clock)
        yoloBenchmarkRunner = YoloBenchmarkRunner(applicationContext, AppPipelineSession.clock)
        previewAudioController = AudioFeedbackController(applicationContext)
        previewHapticController = HapticFeedbackController(applicationContext)
        soundClipNote = if (previewAudioController.isUsingSynthesizedVietnameseVoices()) {
            "7 clip giọng Việt tổng hợp (SoundPool)"
        } else {
            "7 clip ≤300ms dự phòng (res/raw/ — bấm 'Tạo clip Việt' để tổng hợp giọng)"
        }

        voiceOnboarding = VoiceOnboardingController(
            context = applicationContext,
            onStateChanged = { mainHandler.post { renderState() } }
        )

        setupControls()
        syncHeightInputFromProfile()
        renderState()

        if (hasCameraPermission()) {
            if (!AppPipelineSession.fgsStatus.isRunning) {
                startForegroundRuntime()
            }
        } else {
            ensureFallbackImuActive()
            requestRequiredPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        AppPipelineSession.setUiListener { scheduleThrottledUiRender() }
        AppPipelineSession.setImuObserver { imu -> voiceOnboarding.onImuSample(imu) }
        AppPipelineSession.setVoiceAnnouncementObserver { msg ->
            mainHandler.post { voiceOnboarding.speak(msg) }
        }
        if (!pocketDarkMode) {
            AppPipelineSession.attachPreview(binding.previewView)
        }
        if (!AppPipelineSession.fgsStatus.isRunning) {
            ensureFallbackImuActive()
        }
        renderState()
    }

    override fun onStop() {
        super.onStop()
        AppPipelineSession.setUiListener(null)
        AppPipelineSession.setImuObserver(null)
        AppPipelineSession.setVoiceAnnouncementObserver(null)
        voiceOnboarding.stopAlignmentGuidance()
        stopFallbackImu()
        // Tháo PreviewView nhưng GIỮ NGUYÊN CameraForegroundService + CoreEngine + SoundPool + Haptic chạy nền.
        AppPipelineSession.detachPreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopFallbackImu()
        voiceOnboarding.release()
        previewAudioController.release()
        previewHapticController.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        benchmarkExecutor.shutdown()
    }

    /** Bắt sự kiện giữ phím giảm âm lượng 1 giây để chuyển chế độ INDOOR ↔ OUTDOOR không cần nhìn màn hình. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    val triggered = volumeKeyToggle.onVolumeDownPressed(event.eventTime)
                    if (triggered) {
                        val newEnv = AppPipelineSession.toggleEnvironment()
                        previewHapticController.play(HapticPattern.HIGH, interruptCurrent = true)
                        renderState()
                        return true
                    }
                    // Ăn sự kiện lặp khi người dùng đang giữ phím để không giảm âm lượng loa về 0.
                    if (event.repeatCount > 0) return true
                }

                KeyEvent.ACTION_UP -> {
                    volumeKeyToggle.onVolumeDownReleased()
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setupControls() {
        // 1. Điều khiển hệ thống On-Device + Chế độ bỏ túi + Đổi In/Out
        binding.btnToggleCamera.setOnClickListener {
            if (AppPipelineSession.fgsStatus.isRunning) {
                CameraForegroundService.stop(this)
                ensureFallbackImuActive()
                renderState()
            } else if (hasCameraPermission()) {
                startForegroundRuntime()
            } else {
                requestRequiredPermissions()
            }
        }

        binding.btnToggleEnv.setOnClickListener {
            AppPipelineSession.toggleEnvironment()
            previewHapticController.play(HapticPattern.HIGH, interruptCurrent = false)
            renderState()
        }

        binding.btnPocketMode.setOnClickListener {
            enterPocketDarkMode()
        }

        // Chạm giữ 1 giây trên màn hình tối bỏ túi để quay lại màn hình Debug
        binding.pocketDarkOverlay.setOnLongClickListener {
            exitPocketDarkMode()
            true
        }

        binding.btnReloadModels.setOnClickListener {
            AppPipelineSession.requestReloadModels()
            voiceOnboarding.speak("Đang nạp lại mô hình từ bộ nhớ.")
            renderState()
        }

        binding.btnSynthClips.setOnClickListener {
            binding.btnSynthClips.isEnabled = false
            previewAudioController.synthesizeVietnameseClipsOnce { ok, msg ->
                mainHandler.post {
                    soundClipNote = msg
                    binding.btnSynthClips.isEnabled = true
                    if (ok) {
                        AppPipelineSession.reloadAudio?.invoke()
                        previewAudioController.playClip(SoundClipKey.STOP, interruptCurrent = true)
                    }
                    renderState()
                }
            }
        }

        binding.btnTestAlertFeedback.setOnClickListener {
            previewHapticController.play(HapticPattern.CRITICAL, interruptCurrent = true)
            previewAudioController.playClip(SoundClipKey.STOP, interruptCurrent = true)
        }

        binding.btnToggleDebugMock.setOnClickListener {
            val next = !AppPipelineSession.runtimeStatus.debugMockFallbackEnabled
            AppPipelineSession.setDebugMockFallbackEnabled(next)
            renderState()
        }

        // 2. Benchmark Gate 1 (YOLO 416 vs 512 & NPU Spike Depth)
        binding.btnRunYoloBench.setOnClickListener { triggerYoloBenchmark() }
        binding.btnRunNpuSpike.setOnClickListener { triggerNpuSpikeBenchmark() }

        // 3. Voice Onboarding (H_user -> h_cam, L_step + căn góc 10°±2°)
        binding.btnHeightMinus.setOnClickListener {
            voiceOnboarding.adjustHeightByCm(-1.0)
            syncHeightAndNotifyCoreEngine()
            renderState()
        }

        binding.btnHeightPlus.setOnClickListener {
            voiceOnboarding.adjustHeightByCm(1.0)
            syncHeightAndNotifyCoreEngine()
            renderState()
        }

        binding.btnSaveHeight.setOnClickListener {
            val raw = binding.etHeightCm.text?.toString().orEmpty()
            val parsed = VoiceHeightParser.parseHeightCm(raw) ?: raw.toDoubleOrNull()
            if (parsed != null) {
                voiceOnboarding.updateHeightCm(parsed, speakConfirmation = true)
                syncHeightAndNotifyCoreEngine()
            } else {
                voiceOnboarding.speak("Chiều cao không hợp lệ, hãy nhập từ 100 đến 230 xăng ti mét.")
            }
            renderState()
        }

        binding.btnSpeakHeight.setOnClickListener {
            try {
                voiceHeightLauncher.launch(voiceOnboarding.createVoiceHeightIntent())
            } catch (_: ActivityNotFoundException) {
                voiceOnboarding.speak("Thiết bị chưa có bộ nhận dạng giọng nói, hãy dùng nút cộng trừ.")
                renderState()
            }
        }

        binding.btnToggleOnboarding.setOnClickListener {
            if (voiceOnboarding.getState().alignmentActive) {
                voiceOnboarding.stopAlignmentGuidance()
            } else {
                ensureFallbackImuActive()
                voiceOnboarding.startAlignmentGuidance()
            }
            renderState()
        }
    }

    private fun enterPocketDarkMode() {
        pocketDarkMode = true
        binding.pocketDarkOverlay.visibility = View.VISIBLE
        // Tháo PreviewView tiết kiệm GPU/pin trong khi Foreground Service tiếp tục chạy 100% ở nền.
        AppPipelineSession.detachPreview()
        setScreenBrightness(0.01f)
        voiceOnboarding.speak("Đã bật chế độ màn hình tối bỏ túi. Chạm giữ màn hình để thoát.")
    }

    private fun exitPocketDarkMode() {
        pocketDarkMode = false
        binding.pocketDarkOverlay.visibility = View.GONE
        setScreenBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        AppPipelineSession.attachPreview(binding.previewView)
        voiceOnboarding.speak("Đã thoát chế độ màn hình tối.")
        renderState()
    }

    private fun setScreenBrightness(value: Float) {
        val lp = window.attributes
        lp.screenBrightness = value
        window.attributes = lp
    }

    private fun syncHeightInputFromProfile() {
        val cm = voiceOnboarding.getState().bodyProfile.heightCm
        binding.etHeightCm.setText(String.format(Locale.US, "%.0f", cm))
    }

    private fun syncHeightAndNotifyCoreEngine() {
        val profile = voiceOnboarding.getState().bodyProfile
        syncHeightInputFromProfile()
        AppPipelineSession.updateUserBodyMetrics(
            hCamMeters = profile.hCamMeters.toFloat(),
            lStepMeters = profile.lStepMeters.toFloat()
        )
    }

    private fun triggerYoloBenchmark() {
        if (yoloBenchRunning || npuSpikeRunning) return
        yoloBenchRunning = true
        renderState()
        benchmarkExecutor.execute {
            val report = yoloBenchmarkRunner.runAllYoloBenchmarks()
            lastYoloBenchReport = report
            yoloBenchRunning = false
            mainHandler.post { renderState() }
        }
    }

    private fun triggerNpuSpikeBenchmark() {
        if (npuSpikeRunning || yoloBenchRunning) return
        npuSpikeRunning = true
        renderState()
        benchmarkExecutor.execute {
            val report = npuSpikeRunner.runAllDiscovered()
            lastNpuSpikeReport = report
            npuSpikeRunning = false
            mainHandler.post { renderState() }
        }
    }

    private fun ensureFallbackImuActive() {
        if (AppPipelineSession.fgsStatus.isRunning) return
        if (uiFallbackImuController == null) {
            uiFallbackImuController = ImuSensorController(
                context = applicationContext,
                clock = AppPipelineSession.clock,
                onImuUpdated = { imu -> AppPipelineSession.updateImuTelemetry(imu) }
            )
        }
        uiFallbackImuController?.start()
    }

    private fun stopFallbackImu() {
        uiFallbackImuController?.stop()
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACTIVITY_RECOGNITION
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionsLauncher.launch(perms.toTypedArray())
    }

    private fun startForegroundRuntime() {
        stopFallbackImu()
        if (!pocketDarkMode) {
            AppPipelineSession.attachPreview(binding.previewView)
        }
        CameraForegroundService.start(this)
        renderState()
    }

    private fun scheduleThrottledUiRender() {
        if (pocketDarkMode) return
        val nowNs = AppPipelineSession.clock.elapsedRealtimeNanos()
        if (nowNs - lastUiRenderNs >= UI_RENDER_INTERVAL_NS) {
            lastUiRenderNs = nowNs
            mainHandler.post { renderState() }
        }
    }

    private fun renderState() {
        if (pocketDarkMode) return

        binding.debugOverlayView.update(AppPipelineSession.buildOverlayData())

        val state = MainUiFormatter.format(
            runtime = AppPipelineSession.runtimeStatus,
            onboardingState = voiceOnboarding.getState(),
            imuTelemetry = AppPipelineSession.latestImuTelemetry,
            stepTelemetry = AppPipelineSession.latestStepTelemetry,
            thermalTelemetry = AppPipelineSession.latestThermalTelemetry,
            yoloBenchRunning = yoloBenchRunning,
            yoloBenchReport = lastYoloBenchReport,
            fgsStatus = AppPipelineSession.fgsStatus,
            cameraTelemetry = AppPipelineSession.latestCameraTelemetry,
            npuSpikeRunning = npuSpikeRunning,
            npuSpikeReport = lastNpuSpikeReport,
            dropFolderPath = npuSpikeRunner.getExternalModelsDir().absolutePath,
            soundClipStatusNote = soundClipNote
        )

        binding.tvSafetyBanner.text = state.safetyBannerText
        binding.tvBluetoothWarning.visibility = if (state.bluetoothWarningVisible) View.VISIBLE else View.GONE
        binding.tvEngineSummary.text = state.engineSummaryText
        binding.tvSensorsAndThermal.text = state.sensorsAndThermalText
        binding.tvOnboardingStatus.text = state.onboardingStatusText
        binding.btnToggleOnboarding.text = state.toggleOnboardingButtonText
        val stale = AppPipelineSession.latestImuTelemetry.isStale(AppPipelineSession.clock.elapsedRealtimeNanos())
        binding.imuWarning.visibility = if (stale && AppPipelineSession.fgsStatus.isRunning) View.VISIBLE else View.GONE
        binding.tvImuStatus.text = state.imuStatusText
        binding.tvYoloBenchStatus.text = state.yoloBenchStatusText
        binding.tvNpuSpikeStatus.text = state.npuSpikeStatusText
        binding.tvFgsStatus.text = state.fgsStatusText
        binding.tvCameraStatus.text = state.cameraStatusText
        binding.btnToggleCamera.text = state.toggleFgsCameraButtonText
        binding.btnToggleEnv.text = state.toggleEnvironmentButtonText
        binding.btnToggleDebugMock.text = state.toggleDebugMockButtonText
        binding.btnRunNpuSpike.isEnabled = state.runNpuSpikeButtonEnabled
        binding.btnRunNpuSpike.text = state.runNpuSpikeButtonText
        binding.btnRunYoloBench.isEnabled = state.runYoloBenchButtonEnabled
        binding.btnRunYoloBench.text = state.runYoloBenchButtonText
    }

    companion object {
        private const val UI_RENDER_INTERVAL_NS = 100_000_000L // ~10 Hz UI để giữ 30 FPS CameraX
    }
}
