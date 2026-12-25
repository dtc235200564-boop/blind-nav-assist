package com.blindnav.assist.ml

import android.content.Context
import android.util.Log
import com.blindnav.assist.benchmark.BenchmarkDelegate
import com.blindnav.assist.benchmark.DiscoveredModel
import com.blindnav.assist.benchmark.ModelFileOrigin
import com.blindnav.assist.contract.DetectionFrame
import com.blindnav.assist.mock.detector.ObjectDetector
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import vn.blindnav.core.ClassRegistry
import vn.blindnav.core.RawDetection
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Kết quả 1 lần chạy YOLO trên khung hình CameraX thật gửi sang `BlindNavCoreEngine.onDetections`. */
data class YoloInferenceOutput(
    val rawDetections: List<RawDetection>,
    val inferMs: Long
)

/**
 * Bộ nhận diện vật thể **YOLO26n LiteRT (VN-12 & COCO)** triển khai [ObjectDetector] (TV3 - Final Sprint).
 *
 * - Hỗ trợ trực tiếp model VN-12 (`yolo26n_vn12_fp32.tflite`, output `[1, 16, N]`) từ `classes.yaml` của TV1
 *   và fallback sang `yolo26n_coco_{512,416}_fp32.tflite` (output `[1, 84, N]`).
 * - Hỗ trợ suy luận trực tiếp từ [YuvFrameSnapshot] (CameraX YUV_420_888 xoay Portrait) không tạo Bitmap rác.
 * - Tái sử dụng toàn bộ Direct `ByteBuffer`, ưu tiên GPU Delegate và tự fallback CPU XNNPACK 4 luồng.
 */
class Yolo26nLiteRtDetector private constructor(
    val modelName: String,
    val inputSpec: YoloInputSpec,
    val outputShape: IntArray,
    val activeDelegate: BenchmarkDelegate,
    val fellBackToCpu: Boolean,
    val fallbackReason: String?,
    private val clock: MonotonicClock,
    private val vn12Registry: ClassRegistry?,
    private val interpreter: Interpreter,
    private val gpuDelegate: GpuDelegate?
) : ObjectDetector, Closeable {

    override val detectorName: String = buildString {
        append("YOLO26n LiteRT ($modelName, ${inputSpec.layout} ${inputSpec.width}x${inputSpec.height}, ${activeDelegate.label}")
        if (fellBackToCpu && !fallbackReason.isNullOrBlank()) {
            append(" | GPU lỗi: ${fallbackReason.take(90)}")
        }
        append(")")
    }

    override val isMock: Boolean = false

    private val inputBuffer: ByteBuffer = YoloInputPreprocessor.allocateInputBuffer(inputSpec)
    private val inputScratchFloat: FloatArray = FloatArray(inputSpec.width * inputSpec.height * 3)
    private val outputFloatCount: Int = outputShape.fold(1) { acc, dim -> acc * dim }
    private val outputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(outputFloatCount * 4).order(ByteOrder.nativeOrder())
    private val outputFloatArray: FloatArray = FloatArray(outputFloatCount)

    /** Nạp pixel ARGB (phục vụ benchmark tổng hợp 416 vs 512). */
    fun updateInputPixels(argbPixels: IntArray) {
        YoloInputPreprocessor.fillFromArgbPixels(argbPixels, inputSpec, inputBuffer)
    }

    /** Chạy suy luận trực tiếp từ khung CameraX YUV_420_888 và trả `List<RawDetection>` cho `BlindNavCoreEngine`. */
    @Synchronized
    fun detectRawFromYuv(snapshot: YuvFrameSnapshot): YoloInferenceOutput {
        YuvFrameConverter.fillModelInputBuffer(
            snapshot = snapshot,
            spec = inputSpec,
            destination = inputBuffer,
            imageNet = false,
            scratchFloat = inputScratchFloat
        )
        inputBuffer.rewind()
        outputBuffer.rewind()

        val t0 = clock.elapsedRealtimeNanos()
        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()
        outputBuffer.asFloatBuffer().get(outputFloatArray)

        val objects = YoloPostProcessor.decodeAndNms(
            flatOutput = outputFloatArray,
            outputShape = outputShape,
            inputWidth = inputSpec.width,
            inputHeight = inputSpec.height,
            vn12Registry = vn12Registry
        )
        val t1 = clock.elapsedRealtimeNanos()

        return YoloInferenceOutput(
            rawDetections = YoloPostProcessor.toCoreRawDetections(objects),
            inferMs = ((t1 - t0).coerceAtLeast(0L)) / 1_000_000L
        )
    }

    @Synchronized
    override fun detect(frameId: Long, timestampNs: Long): DetectionFrame {
        inputBuffer.rewind()
        outputBuffer.rewind()

        interpreter.run(inputBuffer, outputBuffer)

        outputBuffer.rewind()
        outputBuffer.asFloatBuffer().get(outputFloatArray)

        val objects = YoloPostProcessor.decodeAndNms(
            flatOutput = outputFloatArray,
            outputShape = outputShape,
            inputWidth = inputSpec.width,
            inputHeight = inputSpec.height,
            vn12Registry = vn12Registry
        )

        return DetectionFrame(
            frameId = frameId,
            timestampNs = timestampNs,
            objects = objects,
            isMock = false
        )
    }

    override fun close() {
        try {
            interpreter.close()
        } catch (_: Throwable) {
        }
        try {
            gpuDelegate?.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "BlindNavYoloLiteRt"
        private const val DEFAULT_CPU_THREADS = 4

        /**
         * Tự động tìm và nạp model YOLO tốt nhất trên máy:
         * ưu tiên `yolo26n_vn12*.tflite` -> `yolo26n_coco_512*.tflite` -> `yolo26n_coco_416*.tflite` -> bất kỳ `*yolo*.tflite` (trừ `*depth*`).
         */
        fun tryCreateFromDevice(
            context: Context,
            vn12Registry: ClassRegistry,
            clock: MonotonicClock = AndroidMonotonicClock()
        ): Yolo26nLiteRtDetector? {
            val candidates = YoloBenchmarkRunner(context, clock).discoverYoloDetectionModels()
            if (candidates.isEmpty()) {
                Log.w(TAG, "Chưa tìm thấy file model YOLO .tflite trên thiết bị.")
                return null
            }

            val chosen = candidates.firstOrNull { it.name.lowercase(Locale.US).contains("vn12") }
                ?: candidates.firstOrNull { it.name.lowercase(Locale.US).contains("512") }
                ?: candidates.firstOrNull { it.name.lowercase(Locale.US).contains("416") }
                ?: candidates.first()

            return try {
                val mapped = mapBuffer(context, chosen)
                create(
                    modelName = chosen.name,
                    modelBuffer = mapped,
                    preferGpu = true,
                    vn12Registry = vn12Registry,
                    clock = clock
                )
            } catch (ex: Throwable) {
                Log.e(TAG, "Không thể nạp YOLO model ${chosen.name}", ex)
                null
            }
        }

        private fun mapBuffer(context: Context, model: DiscoveredModel): MappedByteBuffer {
            return when (model.origin) {
                ModelFileOrigin.EXTERNAL_APP_DIR -> {
                    val f = requireNotNull(model.file)
                    FileInputStream(f).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()) }
                }

                ModelFileOrigin.APK_ASSETS -> {
                    val p = requireNotNull(model.assetPath)
                    context.assets.openFd(p).use { afd ->
                        FileInputStream(afd.fileDescriptor).use {
                            it.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                        }
                    }
                }
            }
        }

        /** Khởi tạo [Yolo26nLiteRtDetector] từ [modelBuffer] đã mmap; tự thử GPU Delegate trước rồi fallback CPU. */
        fun create(
            modelName: String,
            modelBuffer: MappedByteBuffer,
            preferGpu: Boolean = true,
            cpuThreads: Int = DEFAULT_CPU_THREADS,
            vn12Registry: ClassRegistry? = null,
            clock: MonotonicClock = AndroidMonotonicClock()
        ): Yolo26nLiteRtDetector {
            var gpuFailReason: String? = null
            if (preferGpu) {
                var delegate: GpuDelegate? = null
                var interp: Interpreter? = null
                try {
                    val opts = try {
                        CompatibilityList().use { compat ->
                            if (compat.isDelegateSupportedOnThisDevice) {
                                compat.bestOptionsForThisDevice
                            } else {
                                GpuDelegateFactory.Options()
                            }
                        }
                    } catch (_: Throwable) {
                        GpuDelegateFactory.Options()
                    }.apply {
                        setPrecisionLossAllowed(true)
                    }
                    delegate = GpuDelegate(opts)
                    val iOpts = Interpreter.Options().addDelegate(delegate)
                    interp = Interpreter(modelBuffer, iOpts)
                    interp.allocateTensors()
                    interp.checkTensorTypes()

                    val inSpec = YoloInputPreprocessor.parseInputSpec(interp.getInputTensor(0).shape())
                    val outShape = interp.getOutputTensor(0).shape()
                    return Yolo26nLiteRtDetector(
                        modelName = modelName,
                        inputSpec = inSpec,
                        outputShape = outShape,
                        activeDelegate = BenchmarkDelegate.GPU,
                        fellBackToCpu = false,
                        fallbackReason = null,
                        clock = clock,
                        vn12Registry = vn12Registry,
                        interpreter = interp,
                        gpuDelegate = delegate
                    )
                } catch (ex: Throwable) {
                    gpuFailReason = "${ex.javaClass.simpleName}: ${ex.message}"
                    Log.w(TAG, "GPU delegate lỗi cho YOLO [$modelName] -> fallback CPU: $gpuFailReason")
                    try {
                        interp?.close()
                    } catch (_: Throwable) {
                    }
                    try {
                        delegate?.close()
                    } catch (_: Throwable) {
                    }
                }
            }

            val cpuOpts = Interpreter.Options()
                .setNumThreads(cpuThreads)
                .setUseXNNPACK(true)
            val cpuInterp = Interpreter(modelBuffer, cpuOpts)
            try {
                cpuInterp.allocateTensors()
                cpuInterp.checkTensorTypes()
                val inSpec = YoloInputPreprocessor.parseInputSpec(cpuInterp.getInputTensor(0).shape())
                val outShape = cpuInterp.getOutputTensor(0).shape()

                return Yolo26nLiteRtDetector(
                    modelName = modelName,
                    inputSpec = inSpec,
                    outputShape = outShape,
                    activeDelegate = if (preferGpu) BenchmarkDelegate.CPU_FALLBACK else BenchmarkDelegate.CPU_XNNPACK,
                    fellBackToCpu = preferGpu,
                    fallbackReason = gpuFailReason,
                    clock = clock,
                    vn12Registry = vn12Registry,
                    interpreter = cpuInterp,
                    gpuDelegate = null
                )
            } catch (error: Throwable) {
                cpuInterp.close()
                throw error
            }
        }
    }
}
