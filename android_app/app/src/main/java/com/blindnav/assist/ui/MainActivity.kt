package com.blindnav.assist.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.camera.CameraXController
import com.blindnav.assist.databinding.ActivityMainBinding
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.detector.MockObjectDetector
import com.blindnav.assist.pipeline.MockPipelineCoordinator
import com.blindnav.assist.pipeline.PipelineRunState
import com.blindnav.assist.time.AndroidMonotonicClock

/**
 * Màn hình kiểm thử tối giản của ứng dụng khung Android (TV3 - Ngày 2 / Thứ 3).
 *
 * Nguyên tắc kiến trúc:
 * - Tách rời điều khiển CameraX vào [CameraXController], pipeline vào [MockPipelineCoordinator],
 *   và định dạng hiển thị vào [MainUiFormatter].
 * - Luôn hiển thị cảnh báo ứng dụng đang chạy dữ liệu MOCK, không dùng hỗ trợ di chuyển thực tế.
 * - Giới hạn nhịp cập nhật UI (~10 Hz) để CameraX `ImageAnalysis` giữ trọn 30 FPS ở luồng nền.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val monotonicClock = AndroidMonotonicClock()
    private val mockDetector = MockObjectDetector()
    private val mockDepthEstimator = MockDepthEstimator()
    private val pipelineCoordinator = MockPipelineCoordinator(
        clock = monotonicClock,
        detector = mockDetector,
        depthEstimator = mockDepthEstimator
    )

    private lateinit var cameraXController: CameraXController

    @Volatile
    private var latestCameraTelemetry: CameraTelemetry = CameraTelemetry()

    @Volatile
    private var lastUiRenderNs: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val offlineTick = object : Runnable {
        override fun run() {
            if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
                pipelineCoordinator.stepFrame()
                renderState()
                mainHandler.postDelayed(this, OFFLINE_MOCK_TICK_MS)
            }
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCameraPipeline()
        } else {
            latestCameraTelemetry = CameraTelemetry(
                status = CameraStatus.PERMISSION_REQUIRED,
                errorMessage = "Người dùng chưa cấp quyền CAMERA — có thể dùng chế độ Mock Offline."
            )
            renderState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraXController = CameraXController(
            context = this,
            clock = monotonicClock,
            onFrameReady = { imageMeta, timestampNs, telemetry ->
                latestCameraTelemetry = telemetry
                pipelineCoordinator.processCameraFrame(imageMeta, timestampNs)
                scheduleThrottledUiRender(timestampNs)
            },
            onStatusChanged = { telemetry ->
                latestCameraTelemetry = telemetry
                mainHandler.post { renderState() }
            }
        )

        setupControls()

        // Chạy sẵn 1 khung hình mẫu để luôn có dữ liệu kiểm tra ngay khi mở app.
        pipelineCoordinator.stepFrame()
        renderState()

        if (hasCameraPermission()) {
            startCameraPipeline()
        } else {
            latestCameraTelemetry = CameraTelemetry(status = CameraStatus.PERMISSION_REQUIRED)
            renderState()
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onStop() {
        super.onStop()
        stopOfflineLoop()
        cameraXController.stop()
        if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING_CAMERAX) {
            pipelineCoordinator.pause()
        }
        renderState()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        cameraXController.release()
    }

    private fun setupControls() {
        binding.btnToggleCamera.setOnClickListener {
            val active = latestCameraTelemetry.status == CameraStatus.STREAMING ||
                latestCameraTelemetry.status == CameraStatus.STARTING
            if (active) {
                cameraXController.stop()
                pipelineCoordinator.pause()
                renderState()
            } else if (hasCameraPermission()) {
                startCameraPipeline()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        binding.btnToggleOfflineMock.setOnClickListener {
            if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
                stopOfflineLoop()
            } else {
                cameraXController.stop()
                startOfflineLoop()
            }
            renderState()
        }

        binding.btnStepFrame.setOnClickListener {
            pipelineCoordinator.stepFrame()
            renderState()
        }

        binding.btnCycleEnvMode.setOnClickListener {
            pipelineCoordinator.cycleEnvironmentMode()
            if (pipelineCoordinator.getRunState() != PipelineRunState.RUNNING_CAMERAX) {
                pipelineCoordinator.stepFrame()
            }
            renderState()
        }

        binding.btnCycleDetectorScenario.setOnClickListener {
            mockDetector.cycleScenario()
            if (pipelineCoordinator.getRunState() != PipelineRunState.RUNNING_CAMERAX) {
                pipelineCoordinator.stepFrame()
            }
            renderState()
        }

        binding.btnCycleDepthProfile.setOnClickListener {
            mockDepthEstimator.cycleProfile()
            if (pipelineCoordinator.getRunState() != PipelineRunState.RUNNING_CAMERAX) {
                pipelineCoordinator.stepFrame()
            }
            renderState()
        }
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startCameraPipeline() {
        stopOfflineLoop()
        pipelineCoordinator.startCameraXMode()
        cameraXController.start(lifecycleOwner = this, previewView = binding.previewView)
        renderState()
    }

    private fun startOfflineLoop() {
        pipelineCoordinator.start()
        mainHandler.removeCallbacks(offlineTick)
        mainHandler.post(offlineTick)
    }

    private fun stopOfflineLoop() {
        if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
            pipelineCoordinator.pause()
        }
        mainHandler.removeCallbacks(offlineTick)
    }

    private fun scheduleThrottledUiRender(nowNs: Long) {
        if (nowNs - lastUiRenderNs >= UI_RENDER_INTERVAL_NS) {
            lastUiRenderNs = nowNs
            mainHandler.post { renderState() }
        }
    }

    private fun renderState() {
        val state = MainUiFormatter.format(
            runState = pipelineCoordinator.getRunState(),
            mode = pipelineCoordinator.getMode(),
            environmentMode = pipelineCoordinator.getEnvironmentMode(),
            cameraTelemetry = latestCameraTelemetry,
            detectorName = mockDetector.detectorName,
            depthName = mockDepthEstimator.estimatorName,
            detectionScenario = mockDetector.currentScenario(),
            depthProfile = mockDepthEstimator.currentProfile(),
            snapshot = pipelineCoordinator.getLatestSnapshot()
        )

        binding.tvAppStatus.text = state.appStatusText
        binding.tvCameraStatus.text = state.cameraStatusText
        binding.tvDetectorStatus.text = state.detectorStatusText
        binding.tvDepthStatus.text = state.depthStatusText
        binding.tvContractsStatus.text = state.modeAndContractsText
        binding.tvFrameId.text = state.frameIdText
        binding.tvTimestampNs.text = state.timestampNsText
        binding.tvStepTimings.text = state.stepTimingText
        binding.tvSyncStatus.text = state.syncStatusText
        binding.tvDetectedObjects.text = state.detectedObjectsText
        binding.tvMockDepth.text = state.mockDepthText
        binding.btnToggleCamera.text = state.toggleCameraButtonText
        binding.btnToggleOfflineMock.text = state.toggleOfflineMockButtonText
    }

    companion object {
        private const val OFFLINE_MOCK_TICK_MS = 1000L
        private const val UI_RENDER_INTERVAL_NS = 100_000_000L // ~10 Hz cho UI để CameraX giữ 30 FPS
    }
}
