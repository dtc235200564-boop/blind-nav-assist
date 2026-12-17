package com.blindnav.assist.ml

import android.content.Context
import android.util.Log
import com.blindnav.assist.benchmark.BenchmarkDelegate
import com.blindnav.assist.benchmark.DiscoveredModel
import com.blindnav.assist.benchmark.LiteRtNpuSpikeRunner
import com.blindnav.assist.benchmark.ModelFileOrigin
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import vn.blindnav.core.Environment
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Đầu ra bản đồ độ sâu thật từ [DepthLiteRtEstimator] đưa thẳng vào `BlindNavCoreEngine.onDepthMap(...)`. */
data class DepthMapOutput(
    val depthMap: FloatArray,
    val width: Int,
    val height: Int,
    val inferMs: Long,
    val modelName: String,
    val delegate: BenchmarkDelegate
)

/**
 * Bộ suy luận Depth thật bằng **LiteRT** chạy luồng nền song song với YOLO (TV3 - Final Sprint).
 *
 * Hỗ trợ đồng thời cả 2 phương án Gate 1:
 * 1. **1 checkpoint chung In+Out** (`yolo26n_depth_384.tflite` / `yolo26n_depth_512.tflite`).
 * 2. **2 checkpoint riêng Indoor & Outdoor** (`depth_anything_v2*indoor*.tflite` & `*outdoor*.tflite`):
 *    nạp sẵn cả hai lúc khởi động và đổi con trỏ tức thời khi người dùng giữ phím giảm âm lượng 1 giây.
 *
 * Tái sử dụng Direct `ByteBuffer` để tránh cấp phát rác (OOM/GC stall).
 */
class DepthLiteRtEstimator private constructor(
    private val clock: MonotonicClock,
    private val indoorSlot: ModelSlot?,
    private val outdoorSlot: ModelSlot?
) : Closeable {

    private class ModelSlot(
        val modelName: String,
        val inputSpec: YoloInputSpec,
        val outWidth: Int,
        val outHeight: Int,
        val delegate: BenchmarkDelegate,
        val interpreter: Interpreter,
        val gpuDelegate: GpuDelegate?
    ) : Closeable {
        val imageNet = needsImageNet(modelName)
        val normalization = if (imageNet) "ImageNet" else "RGB 0–1"
        init {
            Log.i(TAG, "$modelName normalization=$normalization")
        }

        val inputBuffer: ByteBuffer = YoloInputPreprocessor.allocateInputBuffer(inputSpec)
        val outputFloatCount: Int = outWidth * outHeight
        val outputBuffer: ByteBuffer =
            ByteBuffer.allocateDirect(outputFloatCount * 4).order(ByteOrder.nativeOrder())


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
    }

    @Volatile
    private var activeEnvironment: Environment = Environment.OUTDOOR

    val isDualCheckpoint: Boolean
        get() = indoorSlot != null && outdoorSlot != null && indoorSlot !== outdoorSlot

    fun activeModelSummary(): String {
        val slot = activeSlot() ?: return "Thiếu checkpoint Depth $activeEnvironment"
        return "${slot.modelName} (${slot.inputSpec.layout} ${slot.inputSpec.width}x${slot.inputSpec.height} -> ${slot.outWidth}x${slot.outHeight}, ${slot.delegate.label}, ${slot.normalization})"
    }

    fun setEnvironment(env: Environment) {
        activeEnvironment = env
    }

    private fun activeSlot() = checkpoint(activeEnvironment, indoorSlot, outdoorSlot)

    /** Chạy suy luận Depth từ [snapshot] đã xoay Portrait; an toàn để chạy trên `DepthInferenceThread`. */
    @Synchronized
    fun estimateDepthMap(snapshot: YuvFrameSnapshot): DepthMapOutput? {
        val slot = activeSlot() ?: return null

        YuvFrameConverter.fillModelInputBuffer(snapshot, slot.inputSpec, slot.inputBuffer, slot.imageNet)
        slot.inputBuffer.rewind()
        slot.outputBuffer.rewind()

        val t0 = clock.elapsedRealtimeNanos()
        slot.interpreter.run(slot.inputBuffer, slot.outputBuffer)
        slot.outputBuffer.rewind()
        val result = FloatArray(slot.outputFloatCount)
        slot.outputBuffer.asFloatBuffer().get(result)

        val t1 = clock.elapsedRealtimeNanos()
        val inferMs = ((t1 - t0).coerceAtLeast(0L)) / 1_000_000L

        // Trả bản sao kích thước nhỏ (vd 384x384 hoặc 308x308) để CoreEngine không bị ghi đè khi chạy đa luồng.
        return DepthMapOutput(
            depthMap = result,
            width = slot.outWidth,
            height = slot.outHeight,
            inferMs = inferMs,
            modelName = slot.modelName,
            delegate = slot.delegate
        )
    }

    override fun close() {
        indoorSlot?.close()
        if (outdoorSlot !== indoorSlot) {
            outdoorSlot?.close()
        }
    }

    companion object {
        private const val TAG = "BlindNavDepthLiteRt"
        private const val DEFAULT_CPU_THREADS = 4

        /**
         * Tự động phát hiện và nạp model Depth `.tflite` trong `/files/models/` hoặc `assets/models/`.
         * Trả `null` nếu chưa có file `.tflite` Depth nào trên máy (để Watchdog tự kích hoạt FAIL_SAFE an toàn).
         */
        fun tryCreateFromDevice(
            context: Context,
            clock: MonotonicClock = AndroidMonotonicClock(),
            onMissingFiles: () -> Unit = {}
        ): DepthLiteRtEstimator? {
            val discovered = LiteRtNpuSpikeRunner(context, clock).discoverModels().filter { m ->
                val lower = m.name.lowercase(Locale.US)
                lower.contains("dav2") || lower.contains("depth") || lower.contains("metric") ||
                    lower.contains("indoor") || lower.contains("outdoor")
            }
            if (discovered.isEmpty()) {
                onMissingFiles()
                Log.w(TAG, "Chưa tìm thấy file model Depth .tflite trên thiết bị.")
                return null
            }

            val indoorModel = discovered.firstOrNull { it.name.lowercase(Locale.US).contains("indoor") }
            val outdoorModel = discovered.firstOrNull { it.name.lowercase(Locale.US).contains("outdoor") }

            return if (indoorModel != null || outdoorModel != null) {
                val inSlot = indoorModel?.let { loadSlot(context, it) }
                val outSlot = outdoorModel?.let { loadSlot(context, it) }
                if (inSlot == null && outSlot == null) null else DepthLiteRtEstimator(clock, inSlot, outSlot)
            } else {
                // Ưu tiên yolo26n_depth_384.tflite (theo device_calibration.json), rồi đến model depth đầu tiên.
                val preferred = discovered.firstOrNull { it.name.lowercase(Locale.US).contains("384") }
                    ?: discovered.first()
                val sharedSlot = loadSlot(context, preferred) ?: return null
                DepthLiteRtEstimator(clock, indoorSlot = sharedSlot, outdoorSlot = sharedSlot)
            }
        }

        private fun loadSlot(context: Context, model: DiscoveredModel): ModelSlot? {
            return try {
                val mapped = mapModelBuffer(context, model)
                buildSlot(model.name, mapped, preferGpu = true)
            } catch (ex: Throwable) {
                Log.e(TAG, "Không thể nạp Depth model ${model.name}", ex)
                null
            }
        }

        private fun buildSlot(name: String, buffer: MappedByteBuffer, preferGpu: Boolean): ModelSlot {
            if (preferGpu) {
                val gpuOk = try {
                    CompatibilityList().use { it.isDelegateSupportedOnThisDevice }
                } catch (_: Throwable) {
                    false
                }
                if (gpuOk) {
                    var gpuDelegate: GpuDelegate? = null
                    var interp: Interpreter? = null
                    try {
                        val compat = CompatibilityList()
                        val opts = compat.bestOptionsForThisDevice
                        compat.close()
                        gpuDelegate = GpuDelegate(opts)
                        interp = Interpreter(buffer, Interpreter.Options().addDelegate(gpuDelegate))
                        interp.allocateTensors()
                        interp.checkTensorTypes()
                        val inSpec = YoloInputPreprocessor.parseInputSpec(interp.getInputTensor(0).shape())
                        val (outH, outW) = parseDepthOutputHw(interp.getOutputTensor(0).shape())
                        Log.d(TAG, "Loaded Depth [$name] on GPU: in=$inSpec -> out=${outW}x${outH}")
                        return ModelSlot(name, inSpec, outW, outH, BenchmarkDelegate.GPU, interp, gpuDelegate)
                    } catch (ex: Throwable) {
                        Log.w(TAG, "GPU delegate lỗi cho Depth [$name] -> fallback CPU: ${ex.message}")
                        try {
                            interp?.close()
                        } catch (_: Throwable) {
                        }
                        try {
                            gpuDelegate?.close()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }

            val cpuOpts = Interpreter.Options().setNumThreads(DEFAULT_CPU_THREADS).setUseXNNPACK(true)
            val cpuInterp = Interpreter(buffer, cpuOpts)
            try {
                cpuInterp.allocateTensors()
                cpuInterp.checkTensorTypes()
                val inSpec = YoloInputPreprocessor.parseInputSpec(cpuInterp.getInputTensor(0).shape())
                val (outH, outW) = parseDepthOutputHw(cpuInterp.getOutputTensor(0).shape())
                Log.d(TAG, "Loaded Depth [$name] on CPU XNNPACK: in=$inSpec -> out=${outW}x${outH}")
                return ModelSlot(name, inSpec, outW, outH, BenchmarkDelegate.CPU_FALLBACK, cpuInterp, null)
            } catch (error: Throwable) {
                cpuInterp.close()
                throw error
            }
        }

        /** Suy ra `(height, width)` từ các dạng shape Depth phổ biến: `[1, H, W]`, `[1, 1, H, W]`, `[1, H, W, 1]`. */
        fun parseDepthOutputHw(shape: IntArray): Pair<Int, Int> {
            return when {
                shape.size == 3 && shape[0] == 1 -> shape[1] to shape[2]
                shape.size == 4 && shape[0] == 1 && shape[1] == 1 -> shape[2] to shape[3]
                shape.size == 4 && shape[0] == 1 && shape[3] == 1 -> shape[1] to shape[2]
                shape.size == 2 -> shape[0] to shape[1]
                else -> throw IllegalArgumentException("Shape output Depth không hỗ trợ: ${shape.contentToString()}")
            }
        }

        private fun mapModelBuffer(context: Context, model: DiscoveredModel): MappedByteBuffer {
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
    }
}
