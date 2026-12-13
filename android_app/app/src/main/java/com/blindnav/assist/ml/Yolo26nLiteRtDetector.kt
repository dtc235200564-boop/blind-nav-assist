package com.blindnav.assist.ml

import com.blindnav.assist.benchmark.BenchmarkDelegate
import com.blindnav.assist.contract.DetectionFrame
import com.blindnav.assist.mock.detector.ObjectDetector
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer

/**
 * Bộ nhận diện vật thể **YOLO26n COCO LiteRT** triển khai trực tiếp interface [ObjectDetector] (TV3 - Ngày 4 / Thứ 5).
 *
 * Đặc điểm:
 * - Tương thích spec của TV1: input **`NCHW [1, 3, H, W]`** (416px hoặc 512px, có tự hỗ trợ NHWC)
 *   và output **`[1, 84, N]`** + NMS nhẹ 6 lớp COCO qua [YoloPostProcessor].
 * - Tái sử dụng toàn bộ `ByteBuffer` đầu vào/đầu ra để tránh cấp phát rác (GC stall) khi chạy ≥ 15 FPS.
 * - Ưu tiên **GPU Delegate** và tự fallback **CPU XNNPACK (4 luồng)** nếu GPU không hỗ trợ op.
 */
class Yolo26nLiteRtDetector private constructor(
    val modelName: String,
    val inputSpec: YoloInputSpec,
    val outputShape: IntArray,
    val activeDelegate: BenchmarkDelegate,
    val fellBackToCpu: Boolean,
    val fallbackReason: String?,
    private val interpreter: Interpreter,
    private val gpuDelegate: GpuDelegate?
) : ObjectDetector, Closeable {

    override val detectorName: String =
        "YOLO26n LiteRT ($modelName, ${inputSpec.layout} ${inputSpec.width}x${inputSpec.height}, ${activeDelegate.label})"

    override val isMock: Boolean = false

    private val inputBuffer: ByteBuffer = YoloInputPreprocessor.allocateInputBuffer(inputSpec)
    private val outputFloatCount: Int = outputShape.fold(1) { acc, dim -> acc * dim }
    private val outputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(outputFloatCount * 4).order(ByteOrder.nativeOrder())
    private val outputFloatArray: FloatArray = FloatArray(outputFloatCount)

    /** Nạp pixel ARGB (đã resize đúng `inputSpec.width x inputSpec.height`) trước khi gọi [detect]. */
    fun updateInputPixels(argbPixels: IntArray) {
        YoloInputPreprocessor.fillFromArgbPixels(argbPixels, inputSpec, inputBuffer)
    }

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
            inputHeight = inputSpec.height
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
        private const val DEFAULT_CPU_THREADS = 4

        /**
         * Khởi tạo [Yolo26nLiteRtDetector] từ [modelBuffer] đã mmap; tự thử GPU Delegate trước rồi fallback CPU.
         */
        fun create(
            modelName: String,
            modelBuffer: MappedByteBuffer,
            preferGpu: Boolean = true,
            cpuThreads: Int = DEFAULT_CPU_THREADS
        ): Yolo26nLiteRtDetector {
            var gpuFailReason: String? = null
            if (preferGpu) {
                val gpuSupported = try {
                    CompatibilityList().use { it.isDelegateSupportedOnThisDevice }
                } catch (_: Throwable) {
                    false
                }

                if (gpuSupported) {
                    var delegate: GpuDelegate? = null
                    var interp: Interpreter? = null
                    try {
                        val compat = CompatibilityList()
                        val opts = compat.bestOptionsForThisDevice
                        compat.close()
                        delegate = GpuDelegate(opts)
                        val iOpts = Interpreter.Options().addDelegate(delegate)
                        interp = Interpreter(modelBuffer, iOpts)
                        interp.allocateTensors()

                        val inSpec = YoloInputPreprocessor.parseInputSpec(interp.getInputTensor(0).shape())
                        val outShape = interp.getOutputTensor(0).shape()
                        return Yolo26nLiteRtDetector(
                            modelName = modelName,
                            inputSpec = inSpec,
                            outputShape = outShape,
                            activeDelegate = BenchmarkDelegate.GPU,
                            fellBackToCpu = false,
                            fallbackReason = null,
                            interpreter = interp,
                            gpuDelegate = delegate
                        )
                    } catch (ex: Throwable) {
                        gpuFailReason = "${ex.javaClass.simpleName}: ${ex.message}"
                        try {
                            interp?.close()
                        } catch (_: Throwable) {
                        }
                        try {
                            delegate?.close()
                        } catch (_: Throwable) {
                        }
                    }
                } else {
                    gpuFailReason = "Thiết bị không hỗ trợ LiteRT GPU Delegate"
                }
            }

            val cpuOpts = Interpreter.Options()
                .setNumThreads(cpuThreads)
                .setUseXNNPACK(true)
            val cpuInterp = Interpreter(modelBuffer, cpuOpts)
            cpuInterp.allocateTensors()
            val inSpec = YoloInputPreprocessor.parseInputSpec(cpuInterp.getInputTensor(0).shape())
            val outShape = cpuInterp.getOutputTensor(0).shape()

            return Yolo26nLiteRtDetector(
                modelName = modelName,
                inputSpec = inSpec,
                outputShape = outShape,
                activeDelegate = if (preferGpu) BenchmarkDelegate.CPU_FALLBACK else BenchmarkDelegate.CPU_XNNPACK,
                fellBackToCpu = preferGpu,
                fallbackReason = gpuFailReason,
                interpreter = cpuInterp,
                gpuDelegate = null
            )
        }
    }
}
