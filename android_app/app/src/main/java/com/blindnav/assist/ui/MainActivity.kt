package com.blindnav.assist.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import com.blindnav.assist.databinding.ActivityMainBinding
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.detector.MockObjectDetector
import com.blindnav.assist.pipeline.MockPipelineCoordinator
import com.blindnav.assist.pipeline.PipelineRunState
import com.blindnav.assist.time.AndroidMonotonicClock

/**
 * Màn hình kiểm thử tối giản của ứng dụng khung Android (TV3 - Ngày 1).
 *
 * Nguyên tắc kiến trúc:
 * - Không chứa logic nhận diện, ước lượng khoảng cách hay định dạng dữ liệu.
 * - Chỉ gắn sự kiện nút bấm tới [MockPipelineCoordinator] và hiển thị [MainUiState].
 * - Luôn hiển thị cảnh báo rõ ứng dụng đang chạy bằng dữ liệu MOCK, không dùng để hỗ trợ di chuyển thực tế.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val mockDetector = MockObjectDetector()
    private val mockDepthEstimator = MockDepthEstimator()
    private val pipelineCoordinator = MockPipelineCoordinator(
        clock = AndroidMonotonicClock(),
        detector = mockDetector,
        depthEstimator = mockDepthEstimator
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val periodicTick = object : Runnable {
        override fun run() {
            if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
                pipelineCoordinator.stepFrame()
                renderState()
                mainHandler.postDelayed(this, MOCK_TICK_INTERVAL_MS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupControls()
        // Chạy sẵn 1 khung hình mẫu khi mở app để dễ kiểm tra ngay trạng thái Mock Detector & Mock Depth.
        pipelineCoordinator.stepFrame()
        renderState()
    }

    override fun onStop() {
        super.onStop()
        if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
            stopLoop()
            renderState()
        }
    }

    private fun setupControls() {
        binding.btnToggleRun.setOnClickListener {
            if (pipelineCoordinator.getRunState() == PipelineRunState.RUNNING) {
                stopLoop()
            } else {
                startLoop()
            }
            renderState()
        }

        binding.btnStepFrame.setOnClickListener {
            pipelineCoordinator.stepFrame()
            renderState()
        }

        binding.btnCycleDetectorScenario.setOnClickListener {
            mockDetector.cycleScenario()
            pipelineCoordinator.stepFrame()
            renderState()
        }

        binding.btnCycleDepthProfile.setOnClickListener {
            mockDepthEstimator.cycleProfile()
            pipelineCoordinator.stepFrame()
            renderState()
        }
    }

    private fun startLoop() {
        pipelineCoordinator.start()
        mainHandler.removeCallbacks(periodicTick)
        mainHandler.post(periodicTick)
    }

    private fun stopLoop() {
        pipelineCoordinator.pause()
        mainHandler.removeCallbacks(periodicTick)
    }

    private fun renderState() {
        val state = MainUiFormatter.format(
            runState = pipelineCoordinator.getRunState(),
            mode = pipelineCoordinator.getMode(),
            detectorName = mockDetector.detectorName,
            depthName = mockDepthEstimator.estimatorName,
            detectionScenario = mockDetector.currentScenario(),
            depthProfile = mockDepthEstimator.currentProfile(),
            snapshot = pipelineCoordinator.getLatestSnapshot()
        )

        binding.tvAppStatus.text = state.appStatusText
        binding.tvDetectorStatus.text = state.detectorStatusText
        binding.tvDepthStatus.text = state.depthStatusText
        binding.tvContractsStatus.text = state.modeAndContractsText
        binding.tvFrameId.text = state.frameIdText
        binding.tvTimestampNs.text = state.timestampNsText
        binding.tvSyncStatus.text = state.syncStatusText
        binding.tvDetectedObjects.text = state.detectedObjectsText
        binding.tvMockDepth.text = state.mockDepthText
        binding.btnToggleRun.text = state.toggleRunButtonText
    }

    companion object {
        private const val MOCK_TICK_INTERVAL_MS = 1000L
    }
}
