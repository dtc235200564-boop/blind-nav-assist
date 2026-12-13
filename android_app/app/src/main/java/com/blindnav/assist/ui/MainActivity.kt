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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.blindnav.assist.benchmark.LiteRtNpuSpikeRunner
import com.blindnav.assist.benchmark.NpuSpikeRunReport
import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.databinding.ActivityMainBinding
import com.blindnav.assist.ml.YoloBenchmarkReport
import com.blindnav.assist.ml.YoloBenchmarkRunner
import com.blindnav.assist.onboarding.VoiceHeightParser
import com.blindnav.assist.onboarding.VoiceOnboardingController
import com.blindnav.assist.pipeline.PipelineRunState
import com.blindnav.assist.sensor.ImuSensorController
import com.blindnav.assist.service.AppPipelineSession
import com.blindnav.assist.service.CameraForegroundService
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Màn hình kiểm thử của ứng dụng khung Android (TV3 - Ngày 5 / Thứ 6).
 *
 * Bổ sung Ngày 5:
 * - **Voice Onboarding (không cần nhìn màn hình)**:
 *   - Nhập chiều cao `H_user` bằng giọng nói (`RecognizerIntent`), nút ±1 cm hoặc ô nhập,
 *     tự tính & lưu `h_cam = 0.74·H`, `L_step = 0.415·H` và đọc xác nhận qua TTS tiếng Việt.
 *   - Đọc IMU theo thời gian thực hướng dẫn chỉnh góc máy về `pitch 10° ± 2°`, `|roll| ≤ 5°`
 *     và yêu cầu giữ yên 2 giây trước khi xác nhận hoàn tất.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var npuSpikeRunner: LiteRtNpuSpikeRunner
    private lateinit var yoloBenchmarkRunner: YoloBenchmarkRunner
    private lateinit var voiceOnboarding: VoiceOnboardingController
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
    private var lastUiRenderNs: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val offlineTick = object : Runnable {
        override fun run() {
            if (AppPipelineSession.pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
                AppPipelineSession.pipelineCoordinator.stepFrame()
                renderState()
                mainHandler.postDelayed(this, OFFLINE_MOCK_TICK_MS)
            }
        }
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true || hasCameraPermission()
        if (cameraGranted) {
            startForegroundCameraSession()
        } else {
            AppPipelineSession.updateCameraTelemetry(
                CameraTelemetry(
                    status = CameraStatus.PERMISSION_REQUIRED,
                    errorMessage = "Chưa có quyền CAMERA — vẫn có thể dùng Voice Onboarding & IMU thật."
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
                    syncHeightInputFromProfile()
                }
                renderState()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        npuSpikeRunner = LiteRtNpuSpikeRunner(
            context = applicationContext,
            clock = AppPipelineSession.clock
        )
        yoloBenchmarkRunner = YoloBenchmarkRunner(
            context = applicationContext,
            clock = AppPipelineSession.clock
        )
        voiceOnboarding = VoiceOnboardingController(
            context = applicationContext,
            onStateChanged = {
                mainHandler.post { renderState() }
            }
        )

        setupControls()
        syncHeightInputFromProfile()

        if (AppPipelineSession.pipelineCoordinator.getLatestSnapshot() == null) {
            AppPipelineSession.pipelineCoordinator.stepFrame()
        }
        renderState()

        if (hasCameraPermission()) {
            if (!AppPipelineSession.fgsStatus.isRunning) {
                startForegroundCameraSession()
            }
        } else {
            ensureFallbackImuActive()
            requestRequiredPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        AppPipelineSession.setUiListener {
            scheduleThrottledUiRender()
        }
        AppPipelineSession.setImuObserver { imu ->
            voiceOnboarding.onImuSample(imu)
        }
        AppPipelineSession.attachPreview(binding.previewView)
        if (!AppPipelineSession.fgsStatus.isRunning) {
            ensureFallbackImuActive()
        }
        renderState()
    }

    override fun onStop() {
        super.onStop()
        AppPipelineSession.setUiListener(null)
        AppPipelineSession.setImuObserver(null)
        voiceOnboarding.stopAlignmentGuidance()
        stopOfflineLoop()
        stopFallbackImu()
        // Tháo PreviewView nhưng GIỮ NGUYÊN CameraForegroundService + IMU chạy nền trong túi đeo.
        AppPipelineSession.detachPreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopFallbackImu()
        voiceOnboarding.release()
        mainHandler.removeCallbacksAndMessages(null)
        benchmarkExecutor.shutdown()
    }

    private fun setupControls() {
        // Điều khiển Voice Onboarding (Ngày 5 / Thứ 6)
        binding.btnHeightMinus.setOnClickListener {
            voiceOnboarding.adjustHeightByCm(-1.0)
            syncHeightInputFromProfile()
            renderState()
        }

        binding.btnHeightPlus.setOnClickListener {
            voiceOnboarding.adjustHeightByCm(1.0)
            syncHeightInputFromProfile()
            renderState()
        }

        binding.btnSaveHeight.setOnClickListener {
            val raw = binding.etHeightCm.text?.toString().orEmpty()
            val parsed = VoiceHeightParser.parseHeightCm(raw) ?: raw.toDoubleOrNull()
            if (parsed != null) {
                voiceOnboarding.updateHeightCm(parsed, speakConfirmation = true)
                syncHeightInputFromProfile()
            } else {
                voiceOnboarding.speak("Chiều cao không hợp lệ, hãy nhập từ 100 đến 230 xăng ti mét.")
            }
            renderState()
        }

        binding.btnSpeakHeight.setOnClickListener {
            try {
                voiceHeightLauncher.launch(voiceOnboarding.createVoiceHeightIntent())
            } catch (_: ActivityNotFoundException) {
                voiceOnboarding.speak(
                    "Thiết bị chưa có bộ nhận dạng giọng nói. Hãy dùng nút cộng trừ hoặc nhập trực tiếp chiều cao."
                )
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

        // Điều khiển Camera FGS, Benchmarks & Mock
        binding.btnToggleCamera.setOnClickListener {
            if (AppPipelineSession.fgsStatus.isRunning) {
                CameraForegroundService.stop(this)
                ensureFallbackImuActive()
                renderState()
            } else if (hasCameraPermission()) {
                startForegroundCameraSession()
            } else {
                requestRequiredPermissions()
            }
        }

        binding.btnRunYoloBench.setOnClickListener {
            triggerYoloBenchmark()
        }

        binding.btnRunNpuSpike.setOnClickListener {
            triggerNpuSpikeBenchmark()
        }

        binding.btnToggleOfflineMock.setOnClickListener {
            if (AppPipelineSession.pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
                stopOfflineLoop()
            } else {
                if (AppPipelineSession.fgsStatus.isRunning) {
                    CameraForegroundService.stop(this)
                }
                ensureFallbackImuActive()
                startOfflineLoop()
            }
            renderState()
        }

        binding.btnStepFrame.setOnClickListener {
            AppPipelineSession.pipelineCoordinator.stepFrame()
            renderState()
        }

        binding.btnCycleEnvMode.setOnClickListener {
            AppPipelineSession.pipelineCoordinator.cycleEnvironmentMode()
            if (!AppPipelineSession.fgsStatus.isRunning) {
                AppPipelineSession.pipelineCoordinator.stepFrame()
            }
            renderState()
        }

        binding.btnCycleDetectorScenario.setOnClickListener {
            AppPipelineSession.mockDetector.cycleScenario()
            if (!AppPipelineSession.fgsStatus.isRunning) {
                AppPipelineSession.pipelineCoordinator.stepFrame()
            }
            renderState()
        }

        binding.btnCycleDepthProfile.setOnClickListener {
            AppPipelineSession.mockDepthEstimator.cycleProfile()
            if (!AppPipelineSession.fgsStatus.isRunning) {
                AppPipelineSession.pipelineCoordinator.stepFrame()
            }
            renderState()
        }
    }

    private fun syncHeightInputFromProfile() {
        val cm = voiceOnboarding.getState().bodyProfile.heightCm
        binding.etHeightCm.setText(String.format(Locale.US, "%.0f", cm))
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

    private fun startForegroundCameraSession() {
        stopOfflineLoop()
        stopFallbackImu()
        AppPipelineSession.attachPreview(binding.previewView)
        CameraForegroundService.start(this)
        renderState()
    }

    private fun startOfflineLoop() {
        AppPipelineSession.pipelineCoordinator.start()
        mainHandler.removeCallbacks(offlineTick)
        mainHandler.post(offlineTick)
    }

    private fun stopOfflineLoop() {
        if (AppPipelineSession.pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
            AppPipelineSession.pipelineCoordinator.pause()
        }
        mainHandler.removeCallbacks(offlineTick)
    }

    private fun scheduleThrottledUiRender() {
        val nowNs = AppPipelineSession.clock.elapsedRealtimeNanos()
        if (nowNs - lastUiRenderNs >= UI_RENDER_INTERVAL_NS) {
            lastUiRenderNs = nowNs
            mainHandler.post { renderState() }
        }
    }

    private fun renderState() {
        val state = MainUiFormatter.format(
            runState = AppPipelineSession.pipelineCoordinator.getRunState(),
            mode = AppPipelineSession.pipelineCoordinator.getMode(),
            environmentMode = AppPipelineSession.pipelineCoordinator.getEnvironmentMode(),
            onboardingState = voiceOnboarding.getState(),
            imuTelemetry = AppPipelineSession.latestImuTelemetry,
            yoloBenchRunning = yoloBenchRunning,
            yoloBenchReport = lastYoloBenchReport,
            fgsStatus = AppPipelineSession.fgsStatus,
            cameraTelemetry = AppPipelineSession.latestCameraTelemetry,
            npuSpikeRunning = npuSpikeRunning,
            npuSpikeReport = lastNpuSpikeReport,
            dropFolderPath = npuSpikeRunner.getExternalModelsDir().absolutePath,
            detectorName = AppPipelineSession.mockDetector.detectorName,
            depthName = AppPipelineSession.mockDepthEstimator.estimatorName,
            detectionScenario = AppPipelineSession.mockDetector.currentScenario(),
            depthProfile = AppPipelineSession.mockDepthEstimator.currentProfile(),
            snapshot = AppPipelineSession.pipelineCoordinator.getLatestSnapshot()
        )

        binding.tvAppStatus.text = state.appStatusText
        binding.tvOnboardingStatus.text = state.onboardingStatusText
        binding.btnToggleOnboarding.text = state.toggleOnboardingButtonText
        binding.tvImuStatus.text = state.imuStatusText
        binding.tvYoloBenchStatus.text = state.yoloBenchStatusText
        binding.tvFgsStatus.text = state.fgsStatusText
        binding.tvCameraStatus.text = state.cameraStatusText
        binding.tvNpuSpikeStatus.text = state.npuSpikeStatusText
        binding.tvDetectorStatus.text = state.detectorStatusText
        binding.tvDepthStatus.text = state.depthStatusText
        binding.tvContractsStatus.text = state.modeAndContractsText
        binding.tvFrameId.text = state.frameIdText
        binding.tvTimestampNs.text = state.timestampNsText
        binding.tvStepTimings.text = state.stepTimingText
        binding.tvSyncStatus.text = state.syncStatusText
        binding.tvDetectedObjects.text = state.detectedObjectsText
        binding.tvMockDepth.text = state.mockDepthText
        binding.btnToggleCamera.text = state.toggleFgsCameraButtonText
        binding.btnToggleOfflineMock.text = state.toggleOfflineMockButtonText
        binding.btnRunNpuSpike.isEnabled = state.runNpuSpikeButtonEnabled
        binding.btnRunNpuSpike.text = state.runNpuSpikeButtonText
        binding.btnRunYoloBench.isEnabled = state.runYoloBenchButtonEnabled
        binding.btnRunYoloBench.text = state.runYoloBenchButtonText
    }

    companion object {
        private const val OFFLINE_MOCK_TICK_MS = 1000L
        private const val UI_RENDER_INTERVAL_NS = 100_000_000L
    }
}
