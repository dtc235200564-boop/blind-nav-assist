package com.blindnav.assist.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.blindnav.assist.benchmark.LiteRtNpuSpikeRunner
import com.blindnav.assist.benchmark.NpuSpikeRunReport
import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.databinding.ActivityMainBinding
import com.blindnav.assist.pipeline.PipelineRunState
import com.blindnav.assist.service.AppPipelineSession
import com.blindnav.assist.service.CameraForegroundService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Màn hình kiểm thử tối giản của ứng dụng khung Android (TV3 - Ngày 3 / Thứ 4).
 *
 * Nguyên tắc kiến trúc:
 * - Luồng CameraX được gắn vào [CameraForegroundService] thông qua [AppPipelineSession].
 *   Khi `MainActivity` vào `onStop()` (thu nhỏ app / bỏ điện thoại vào túi đeo), Activity chỉ tháo
 *   `PreviewView` còn Foreground Service vẫn tiếp tục thu khung hình CameraX ở nền.
 * - Tích hợp nút chạy **LiteRT NPU Spike (Gate 1)** trên luồng nền riêng, không chặn UI.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var npuSpikeRunner: LiteRtNpuSpikeRunner
    private val benchmarkExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NpuSpikeBenchmarkThread")
    }

    @Volatile
    private var npuSpikeRunning: Boolean = false

    @Volatile
    private var lastNpuSpikeReport: NpuSpikeRunReport? = null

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
                    errorMessage = "Chưa có quyền CAMERA — không thể bật CameraForegroundService."
                )
            )
            renderState()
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

        setupControls()

        // Đảm bảo luôn có ít nhất 1 khung hình mẫu khi khởi chạy lần đầu.
        if (AppPipelineSession.pipelineCoordinator.getLatestSnapshot() == null) {
            AppPipelineSession.pipelineCoordinator.stepFrame()
        }
        renderState()

        if (hasCameraPermission()) {
            if (!AppPipelineSession.fgsStatus.isRunning) {
                startForegroundCameraSession()
            }
        } else {
            requestRequiredPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        AppPipelineSession.setUiListener {
            scheduleThrottledUiRender()
        }
        AppPipelineSession.attachPreview(binding.previewView)
        renderState()
    }

    override fun onStop() {
        super.onStop()
        AppPipelineSession.setUiListener(null)
        stopOfflineLoop()
        // Chỉ tháo PreviewView — GIỮ NGUYÊN CameraForegroundService chạy nền để kiểm thử chế độ trong túi đeo.
        AppPipelineSession.detachPreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        benchmarkExecutor.shutdown()
    }

    private fun setupControls() {
        binding.btnToggleCamera.setOnClickListener {
            if (AppPipelineSession.fgsStatus.isRunning) {
                CameraForegroundService.stop(this)
                renderState()
            } else if (hasCameraPermission()) {
                startForegroundCameraSession()
            } else {
                requestRequiredPermissions()
            }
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

    private fun triggerNpuSpikeBenchmark() {
        if (npuSpikeRunning) return
        npuSpikeRunning = true
        renderState()

        benchmarkExecutor.execute {
            val report = npuSpikeRunner.runAllDiscovered()
            lastNpuSpikeReport = report
            npuSpikeRunning = false
            mainHandler.post { renderState() }
        }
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
    }

    companion object {
        private const val OFFLINE_MOCK_TICK_MS = 1000L
        private const val UI_RENDER_INTERVAL_NS = 100_000_000L // ~10 Hz cho UI để CameraX giữ 30 FPS
    }
}
