package com.blindnav.assist.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.view.MotionEvent
import androidx.camera.core.FocusMeteringAction
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.blindnav.assist.contract.FrameImageFormat
import com.blindnav.assist.contract.FrameImageMeta
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Trạng thái hoạt động của module CameraX. */
enum class CameraStatus(val label: String) {
    STOPPED("CHƯA BẬT"),
    PERMISSION_REQUIRED("CHỜ CẤP QUYỀN CAMERA"),
    STARTING("ĐANG KHỞI TẠO CAMERAX..."),
    STREAMING("ĐANG THU HÌNH (30 FPS TARGET, 1x, KEEP_ONLY_LATEST)"),
    STREAMING_BACKGROUND("ĐANG THU HÌNH NỀN TRONG FOREGROUND SERVICE (30 FPS, 1x)"),
    ERROR("LỖI CAMERAX")
}

/** Thông số giám sát trực tiếp từ CameraX để hiển thị trên màn hình kiểm thử. */
data class CameraTelemetry(
    val status: CameraStatus = CameraStatus.STOPPED,
    val fps: Double = 0.0,
    val totalFrames: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val rotationDeg: Int = 0,
    val zoomRatio: Float = 1.0f,
    val targetFpsRange: String = "[30, 30]",
    val timestampSource: String = "Chưa đo",
    val backpressureStrategy: String = "STRATEGY_KEEP_ONLY_LATEST",
    val hasPreviewSurface: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Bộ điều khiển CameraX `ImageAnalysis` cho TV3 (Ngày 2 + Ngày 3 / Thứ 4).
 *
 * Cấu hình bám sát spec Bước 1:
 * - Chế độ dọc (Portrait, `Surface.ROTATION_0`).
 * - Ống kính chính sau (`DEFAULT_BACK_CAMERA`) và khóa tỉ lệ zoom = `1.0f` (1x).
 * - Tốc độ mục tiêu `30 FPS` qua `Camera2Interop` (`CONTROL_AE_TARGET_FPS_RANGE = [30, 30]`).
 * - Chiến lược backpressure: `ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST` (bỏ khung cũ, tránh dồn trễ).
 * - Hỗ trợ gắn vòng đời vào [androidx.lifecycle.LifecycleService] (Foreground Service) với `previewView = null`
 *   để tiếp tục thu hình ổn định khi app chạy nền / nằm trong túi đeo ngực.
 */
class CameraXController(
    private val context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val onFrameReady: (ImageProxy, FrameImageMeta, Long, CameraTelemetry) -> Unit,
    private val onStatusChanged: (CameraTelemetry) -> Unit
) {
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CameraXAnalysisThread")
    }
    private val fpsTracker = CameraFpsTracker(windowSize = 30)
    private val timestampNormalizer = CameraTimestampNormalizer(clock = clock)

    @Volatile
    private var sensorTimestampIsRealtime: Boolean = false

    @Volatile
    private var activeZoomRatio: Float = 1.0f

    @Volatile
    private var hasPreviewAttached: Boolean = false

    private var cameraProvider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var bindingGeneration = 0

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attachPreview(view: PreviewView, preview: Preview) {
        view.scaleType = PreviewView.ScaleType.FILL_CENTER
        preview.setSurfaceProvider(view.surfaceProvider)
        hasPreviewAttached = true
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val point = view.meteringPointFactory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).build()
                boundCamera?.let { camera ->
                    if (camera.cameraInfo.isFocusMeteringSupported(action)) {
                        camera.cameraControl.startFocusAndMetering(action)
                    }
                }
                view.performClick()
            }
            true
        }
    }

    private var boundCamera: Camera? = null
    private var activeLifecycleOwner: LifecycleOwner? = null

    /**
     * Khởi chạy CameraX gắn vào [lifecycleOwner].
     * Truyền [previewView] = `null` khi chạy nền không màn hình trong `CameraForegroundService`.
     */
    fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView? = null,
        resetMetrics: Boolean = true
    ) {
        if (resetMetrics) {
            fpsTracker.reset()
            timestampNormalizer.reset()
        }
        activeLifecycleOwner = lifecycleOwner
        onStatusChanged(CameraTelemetry(status = CameraStatus.STARTING))
        bindUseCases(lifecycleOwner, previewView)
    }

    /**
     * Gắn hoặc tháo [PreviewView] mà không dừng luồng `ImageAnalysis` của Foreground Service.
     */
    fun updatePreview(previewView: PreviewView?) {
        val owner = activeLifecycleOwner ?: return
        if (previewView == null) {
            if (cameraProvider == null) {
                bindUseCases(owner, null)
                return
            }
            previewUseCase?.setSurfaceProvider(null)
            hasPreviewAttached = false
        } else if (previewUseCase != null) {
            attachPreview(previewView, previewUseCase!!)
        } else {
            bindUseCases(owner, previewView)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindUseCases(lifecycleOwner: LifecycleOwner, previewView: PreviewView?) {
        val generation = ++bindingGeneration
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener(
            {
                try {
                    if (generation != bindingGeneration || activeLifecycleOwner == null) return@addListener
                    val provider = cameraProviderFuture.get()
                    val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                    val info = cameraSelector.filter(provider.availableCameraInfos).first()
                    val modes = Camera2CameraInfo.from(info).getCameraCharacteristic(
                        CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
                    )
                    val continuous = modes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true
                    val emulator = listOf(Build.FINGERPRINT, Build.HARDWARE, Build.PRODUCT).any { value ->
                        listOf("generic", "emulator", "ranchu", "goldfish", "sdk_gphone").any {
                            value.contains(it, ignoreCase = true)
                        }
                    }
                    cameraProvider = provider

                    val targetFps = Range(TARGET_FPS, TARGET_FPS)
                    fun selector(target: Size) = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                target,
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .apply {
                            if (emulator) setResolutionFilter { sizes, _ ->
                                sizes.filter { maxOf(it.width, it.height) <= 640 && minOf(it.width, it.height) <= 480 }
                            }
                        }
                        .build()

                    val analysisBuilder = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .setTargetRotation(Surface.ROTATION_0)
                        .setResolutionSelector(selector(TARGET_PORTRAIT_SIZE))
                    Camera2Interop.Extender(analysisBuilder)
                        .apply {
                            if (continuous) setCaptureRequestOption(
                                CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                            )
                        }
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetFps)
                    val imageAnalysis = analysisBuilder.build()

                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        handleImageProxy(imageProxy)
                    }

                    provider.unbindAll()

                    val camera = if (previewView != null) {
                        val previewBuilder = Preview.Builder()
                            .setTargetRotation(Surface.ROTATION_0)
                            .setResolutionSelector(selector(if (emulator) TARGET_PORTRAIT_SIZE else Size(960, 1280)))
                        Camera2Interop.Extender(previewBuilder)
                            .apply {
                                if (continuous) setCaptureRequestOption(
                                    CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                )
                            }
                            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetFps)
                        val preview = previewBuilder.build().also {
                            previewUseCase = it
                            attachPreview(previewView, it)
                        }
                        hasPreviewAttached = true
                        provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalysis)
                    } else {
                        hasPreviewAttached = false
                        provider.bindToLifecycle(lifecycleOwner, cameraSelector, imageAnalysis)
                    }
                    boundCamera = camera

                    // Khóa đúng ống kính chính 1x theo quy chuẩn hiệu chuẩn khoảng cách.
                    camera.cameraControl.setZoomRatio(1.0f)
                    activeZoomRatio = camera.cameraInfo.zoomState.value?.zoomRatio ?: 1.0f

                    val c2Info = Camera2CameraInfo.from(camera.cameraInfo)
                    val tsSource = c2Info.getCameraCharacteristic(
                        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE
                    )
                    sensorTimestampIsRealtime =
                        tsSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

                    Log.d(
                        TAG,
                        "CameraX bound: lens=DEFAULT_BACK_1X, zoom=$activeZoomRatio, " +
                            "preview=$hasPreviewAttached, targetFps=$targetFps, sensorRealtime=$sensorTimestampIsRealtime"
                    )

                    val status = if (hasPreviewAttached) {
                        CameraStatus.STREAMING
                    } else {
                        CameraStatus.STREAMING_BACKGROUND
                    }

                    onStatusChanged(
                        CameraTelemetry(
                            status = status,
                            fps = fpsTracker.currentFps(),
                            totalFrames = fpsTracker.totalFrames(),
                            zoomRatio = activeZoomRatio,
                            targetFpsRange = "[30, 30]",
                            hasPreviewSurface = hasPreviewAttached,
                            timestampSource = if (sensorTimestampIsRealtime) {
                                NormalizedTimestampSource.SENSOR_REALTIME.label
                            } else {
                                NormalizedTimestampSource.FALLBACK_SYSTEM_ELAPSED.label
                            }
                        )
                    )
                } catch (ex: Exception) {
                    Log.e(TAG, "Không thể khởi chạy CameraX", ex)
                    onStatusChanged(
                        CameraTelemetry(
                            status = CameraStatus.ERROR,
                            errorMessage = ex.message ?: ex.javaClass.simpleName
                        )
                    )
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    private fun handleImageProxy(imageProxy: ImageProxy) {
        try {
            val normalized = timestampNormalizer.normalize(
                sensorTimestampNs = imageProxy.imageInfo.timestamp,
                sensorTimestampSourceIsRealtime = sensorTimestampIsRealtime
            )
            val fps = fpsTracker.onFrame(normalized.timestampNs)

            val safeRotation = when (imageProxy.imageInfo.rotationDegrees) {
                0, 90, 180, 270 -> imageProxy.imageInfo.rotationDegrees
                else -> 0
            }

            val meta = FrameImageMeta(
                width = imageProxy.width,
                height = imageProxy.height,
                rotationDeg = safeRotation,
                format = FrameImageFormat.YUV_420_888
            )

            val status = if (hasPreviewAttached) {
                CameraStatus.STREAMING
            } else {
                CameraStatus.STREAMING_BACKGROUND
            }

            val telemetry = CameraTelemetry(
                status = status,
                fps = fps,
                totalFrames = fpsTracker.totalFrames(),
                width = meta.width,
                height = meta.height,
                rotationDeg = meta.rotationDeg,
                zoomRatio = activeZoomRatio,
                targetFpsRange = "[30, 30]",
                hasPreviewSurface = hasPreviewAttached,
                timestampSource = normalized.source.label
            )

            onFrameReady(imageProxy, meta, normalized.timestampNs, telemetry)
        } finally {
            // Bắt buộc đóng ImageProxy ngay sau khi xử lý để KEEP_ONLY_LATEST không bị nghẽn luồng.
            imageProxy.close()
        }
    }

    fun stop() {
        bindingGeneration++
        previewUseCase = null
        try {
            cameraProvider?.unbindAll()
        } catch (ex: Exception) {
            Log.w(TAG, "Lỗi khi unbind CameraX: ${ex.message}")
        }
        boundCamera = null
        activeLifecycleOwner = null
        hasPreviewAttached = false
        onStatusChanged(CameraTelemetry(status = CameraStatus.STOPPED))
    }

    fun release() {
        stop()
        analysisExecutor.shutdown()
    }

    companion object {
        private const val TAG = "BlindNavCameraX"
        private const val TARGET_FPS = 30
        // Ràng buộc cạnh ngắn >= 480 kết hợp RATIO_4_3 chọn đúng 640x480 (480x640 Portrait trên máy thật
        // và 640x480 trên cảm biến ngang/webcam Emulator thay vì bị đẩy lên 1280x960).
        private val TARGET_PORTRAIT_SIZE = Size(480, 480)
    }
}
