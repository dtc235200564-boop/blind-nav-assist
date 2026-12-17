package com.blindnav.assist.benchmark

import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Mô tả một file model `.tflite` được phát hiện sẵn sàng để benchmark NPU Spike. */
data class DiscoveredModel(
    val name: String,
    val origin: ModelFileOrigin,
    val file: File? = null,
    val assetPath: String? = null
)

/** Báo cáo tổng hợp 1 lượt chạy NPU Spike trên máy Android test. */
data class NpuSpikeRunReport(
    val deviceSummary: String,
    val gpuDelegateSupportedByDevice: Boolean,
    val dropFolderPath: String,
    val discoveredModels: List<DiscoveredModel>,
    val results: List<DepthBenchmarkResult>,
    val savedReportPath: String? = null
)

/**
 * Bộ chạy NPU Spike bằng LiteRT (TV3 - Ngày 3 / Thứ 4, ưu tiên #1 cho Gate 1).
 *
 * Cách hoạt động:
 * 1. Quét toàn bộ file `*.tflite` ở 2 nguồn:
 *    - Thư mục ngoài của app (`getExternalFilesDir("models")`) -> nạp nhanh qua `adb push` không cần build lại APK.
 *    - `assets/models/` (nếu đặt cục bộ để test; chú ý `.gitignore` đã chặn commit `*.tflite`).
 * 2. Với mỗi model tìm thấy (ví dụ `depth_anything_v2_metric_small_308.tflite`, `yolo26n_depth_384.tflite`):
 *    - Thử chạy **GPU Delegate** trước (`CompatibilityList` + `GpuDelegate`).
 *    - Nếu thiết bị hoặc model gặp op không hỗ trợ GPU, ghi nhận rõ lý do `fallbackReason` và chạy **CPU XNNPACK (4 luồng)**.
 *    - Chạy `warmupRuns = 5` lần làm nóng + `measuredRuns = 30` lần đo chính thức bằng `SystemClock.elapsedRealtimeNanos()`.
 *    - Tính P50, P95 (`L`), Mean, Min, Max, Native Heap (MB) và đánh giá Gate 1 (`L ≤ 150 ms`).
 *    - Xuất log `[NPU_SPIKE]` ra Logcat và lưu file báo cáo `.txt` vào `getExternalFilesDir("benchmark_logs")`.
 *
 * Nguyên tắc trung thực:
 * - Nếu TV2 chưa bàn giao file `.tflite`, runner báo rõ "Chưa có file model .tflite" cùng đường dẫn `adb push`,
 *   tuyệt đối KHÔNG giả lập số liệu Gate 1.
 */
class LiteRtNpuSpikeRunner(
    private val context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val warmupRuns: Int = DEFAULT_WARMUP_RUNS,
    private val measuredRuns: Int = DEFAULT_MEASURED_RUNS,
    private val cpuThreads: Int = DEFAULT_CPU_THREADS
) {

    /** Đường dẫn thư mục để TV3 đẩy file `.tflite` từ PC vào máy thật bằng `adb push`. */
    fun getExternalModelsDir(): File {
        val dir = File(context.getExternalFilesDir(null), MODELS_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /** Tìm tất cả file `.tflite` hiện có trong External Models Dir và `assets/models/`. */
    fun discoverModels(): List<DiscoveredModel> {
        val discovered = mutableListOf<DiscoveredModel>()

        val extDir = getExternalModelsDir()
        extDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".tflite", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                discovered.add(
                    DiscoveredModel(
                        name = file.name,
                        origin = ModelFileOrigin.EXTERNAL_APP_DIR,
                        file = file
                    )
                )
            }

        try {
            context.assets.list(MODELS_DIR_NAME)
                ?.filter { it.endsWith(".tflite", ignoreCase = true) }
                ?.sorted()
                ?.forEach { assetName ->
                    discovered.add(
                        DiscoveredModel(
                            name = assetName,
                            origin = ModelFileOrigin.APK_ASSETS,
                            assetPath = "$MODELS_DIR_NAME/$assetName"
                        )
                    )
                }
        } catch (ex: Exception) {
            Log.w(TAG, "Không thể duyệt assets/$MODELS_DIR_NAME: ${ex.message}")
        }

        return discovered
    }

    /** Kiểm tra phần cứng máy test có hỗ trợ LiteRT GPU Delegate hay không. */
    fun isGpuDelegateSupported(): Boolean {
        return try {
            CompatibilityList().use { it.isDelegateSupportedOnThisDevice }
        } catch (ex: Throwable) {
            Log.w(TAG, "Kiểm tra GPU CompatibilityList lỗi: ${ex.message}")
            false
        }
    }

    /**
     * Chạy benchmark NPU Spike trên toàn bộ model `.tflite` tìm thấy (gọi trên background thread).
     */
    fun runAllDiscovered(): NpuSpikeRunReport {
        val deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ABI=${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"})"
        val gpuSupported = isGpuDelegateSupported()
        val extDirPath = getExternalModelsDir().absolutePath
        val models = discoverModels()

        Log.d(TAG, "[NPU_SPIKE] Bắt đầu phiên đo | device=$deviceInfo | gpuSupported=$gpuSupported | modelsFound=${models.size}")

        if (models.isEmpty()) {
            Log.d(TAG, "[NPU_SPIKE] Chưa có file .tflite nào. Đẩy file từ TV2 vào: $extDirPath")
            return NpuSpikeRunReport(
                deviceSummary = deviceInfo,
                gpuDelegateSupportedByDevice = gpuSupported,
                dropFolderPath = extDirPath,
                discoveredModels = emptyList(),
                results = emptyList(),
                savedReportPath = null
            )
        }

        val results = models.map { model -> benchmarkSingleModel(model, gpuSupported) }
        val savedPath = saveReportToExternalFile(deviceInfo, gpuSupported, results)

        return NpuSpikeRunReport(
            deviceSummary = deviceInfo,
            gpuDelegateSupportedByDevice = gpuSupported,
            dropFolderPath = extDirPath,
            discoveredModels = models,
            results = results,
            savedReportPath = savedPath
        )
    }

    private fun benchmarkSingleModel(
        model: DiscoveredModel,
        gpuSupported: Boolean
    ): DepthBenchmarkResult {
        val modelBuffer = try {
            loadModelBuffer(model)
        } catch (ex: Throwable) {
            return DepthBenchmarkResult(
                modelName = model.name,
                origin = model.origin,
                actualDelegate = BenchmarkDelegate.CPU_XNNPACK,
                fellBackToCpu = false,
                gate1Decision = Gate1Decision.ERROR,
                completedTimestampNs = clock.elapsedRealtimeNanos(),
                errorMessage = "Không thể nạp file model: ${ex.message}"
            )
        }

        // Thử chạy GPU Delegate trước (ưu tiên #1 của Gate 1).
        var gpuFailureReason: String? = null
        if (gpuSupported) {
            try {
                return executeWithInterpreter(
                    model = model,
                    modelBuffer = modelBuffer,
                    useGpuDelegate = true,
                    fellBackToCpu = false,
                    fallbackReason = null
                )
            } catch (ex: Throwable) {
                gpuFailureReason = "${ex.javaClass.simpleName}: ${ex.message}"
                Log.w(TAG, "[NPU_SPIKE] GPU Delegate thất bại cho ${model.name} -> fallback CPU. Lý do: $gpuFailureReason")
            }
        } else {
            gpuFailureReason = "Thiết bị không hỗ trợ LiteRT GPU Delegate (CompatibilityList=false)"
            Log.w(TAG, "[NPU_SPIKE] $gpuFailureReason -> chạy CPU XNNPACK cho ${model.name}")
        }

        // Fallback CPU XNNPACK (4 luồng) và ghi nhận rõ fellBackToCpu = true.
        return try {
            executeWithInterpreter(
                model = model,
                modelBuffer = modelBuffer,
                useGpuDelegate = false,
                fellBackToCpu = true,
                fallbackReason = gpuFailureReason
            )
        } catch (ex: Throwable) {
            DepthBenchmarkResult(
                modelName = model.name,
                origin = model.origin,
                actualDelegate = BenchmarkDelegate.CPU_FALLBACK,
                fellBackToCpu = true,
                fallbackReason = gpuFailureReason,
                gate1Decision = Gate1Decision.ERROR,
                completedTimestampNs = clock.elapsedRealtimeNanos(),
                errorMessage = "Cả GPU và CPU fallback đều lỗi: ${ex.javaClass.simpleName}: ${ex.message}"
            )
        }
    }

    private fun executeWithInterpreter(
        model: DiscoveredModel,
        modelBuffer: MappedByteBuffer,
        useGpuDelegate: Boolean,
        fellBackToCpu: Boolean,
        fallbackReason: String?
    ): DepthBenchmarkResult {
        var gpuDelegate: GpuDelegate? = null
        var interpreter: Interpreter? = null

        try {
            val options = Interpreter.Options()
            if (useGpuDelegate) {
                val compatList = CompatibilityList()
                val delegateOptions = compatList.bestOptionsForThisDevice
                compatList.close()
                gpuDelegate = GpuDelegate(delegateOptions)
                options.addDelegate(gpuDelegate)
            } else {
                options.setNumThreads(cpuThreads)
                options.setUseXNNPACK(true)
            }

            interpreter = Interpreter(modelBuffer, options)
            interpreter.allocateTensors()

            val inputTensor = interpreter.getInputTensor(0)
            val outputTensor = interpreter.getOutputTensor(0)
            val inputShapeStr = inputTensor.shape().contentToString()
            val outputShapeStr = outputTensor.shape().contentToString()
            val inputTypeStr = inputTensor.dataType().name
            val outputTypeStr = outputTensor.dataType().name

            // Cấp phát bộ đệm direct đúng kích thước tensor (hỗ trợ mọi kiểu FLOAT32/INT8/UINT8).
            val inputBuffers = Array<Any>(interpreter.inputTensorCount) { idx ->
                val t = interpreter.getInputTensor(idx)
                ByteBuffer.allocateDirect(t.numBytes()).order(ByteOrder.nativeOrder())
            }
            val outputMap = HashMap<Int, Any>(interpreter.outputTensorCount)
            for (idx in 0 until interpreter.outputTensorCount) {
                val t = interpreter.getOutputTensor(idx)
                outputMap[idx] = ByteBuffer.allocateDirect(t.numBytes()).order(ByteOrder.nativeOrder())
            }

            // Làm nóng (warmup) để ổn định shader GPU / cache CPU.
            repeat(warmupRuns) {
                rewindBuffers(inputBuffers, outputMap)
                interpreter.runForMultipleInputsOutputs(inputBuffers, outputMap)
            }

            // Đo chính thức bằng đồng hồ đơn điệu elapsedRealtimeNanos().
            val latenciesMs = ArrayList<Double>(measuredRuns)
            repeat(measuredRuns) {
                rewindBuffers(inputBuffers, outputMap)
                val tStartNs = clock.elapsedRealtimeNanos()
                interpreter.runForMultipleInputsOutputs(inputBuffers, outputMap)
                val tEndNs = clock.elapsedRealtimeNanos()
                latenciesMs.add((tEndNs - tStartNs).toDouble() / 1_000_000.0)
            }

            val p50 = BenchmarkStats.percentile(latenciesMs, 50.0)
            val p95 = BenchmarkStats.percentile(latenciesMs, 95.0)
            val mean = latenciesMs.average()
            val min = latenciesMs.minOrNull() ?: 0.0
            val max = latenciesMs.maxOrNull() ?: 0.0
            val nativeHeapMb = Debug.getNativeHeapAllocatedSize().toDouble() / (1024.0 * 1024.0)
            val decision = BenchmarkStats.evaluateGate1(p95)
            val delegateUsed = when {
                useGpuDelegate -> BenchmarkDelegate.GPU
                fellBackToCpu -> BenchmarkDelegate.CPU_FALLBACK
                else -> BenchmarkDelegate.CPU_XNNPACK
            }

            val result = DepthBenchmarkResult(
                modelName = model.name,
                origin = model.origin,
                actualDelegate = delegateUsed,
                fellBackToCpu = fellBackToCpu,
                fallbackReason = fallbackReason,
                inputShape = inputShapeStr,
                inputDataType = inputTypeStr,
                outputShape = outputShapeStr,
                outputDataType = outputTypeStr,
                warmupRuns = warmupRuns,
                measuredRuns = measuredRuns,
                p50Ms = p50,
                p95Ms = p95,
                meanMs = mean,
                minMs = min,
                maxMs = max,
                nativeHeapMb = nativeHeapMb,
                gate1Decision = decision,
                completedTimestampNs = clock.elapsedRealtimeNanos()
            )
            Log.d(TAG, BenchmarkStats.formatSummary(result))
            return result
        } finally {
            try {
                interpreter?.close()
            } catch (_: Throwable) {
            }
            try {
                gpuDelegate?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun rewindBuffers(inputs: Array<Any>, outputs: Map<Int, Any>) {
        inputs.forEach { (it as? ByteBuffer)?.rewind() }
        outputs.values.forEach { (it as? ByteBuffer)?.rewind() }
    }

    private fun loadModelBuffer(model: DiscoveredModel): MappedByteBuffer {
        return when (model.origin) {
            ModelFileOrigin.EXTERNAL_APP_DIR -> {
                val file = requireNotNull(model.file) { "File model ngoài bị null" }
                FileInputStream(file).use { fis ->
                    fis.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
                }
            }

            ModelFileOrigin.APK_ASSETS -> {
                val path = requireNotNull(model.assetPath) { "Đường dẫn asset model bị null" }
                context.assets.openFd(path).use { afd ->
                    FileInputStream(afd.fileDescriptor).use { fis ->
                        fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                    }
                }
            }
        }
    }

    private fun saveReportToExternalFile(
        deviceInfo: String,
        gpuSupported: Boolean,
        results: List<DepthBenchmarkResult>
    ): String? {
        return try {
            val outDir = File(context.getExternalFilesDir(null), REPORT_DIR_NAME)
            if (!outDir.exists()) outDir.mkdirs()
            val outFile = File(outDir, "gate1_npu_spike_${System.currentTimeMillis()}.txt")
            val content = buildString {
                appendLine("=== GATE 1 NPU SPIKE REPORT (TV3) ===")
                appendLine("Device: $deviceInfo")
                appendLine("GPU Delegate Supported: $gpuSupported")
                appendLine(String.format(Locale.US, "Config: warmup=%d, measured=%d, cpuThreads=%d", warmupRuns, measuredRuns, cpuThreads))
                appendLine()
                results.forEach { r ->
                    appendLine(BenchmarkStats.formatSummary(r))
                }
            }
            outFile.writeText(content)
            outFile.absolutePath
        } catch (ex: Exception) {
            Log.w(TAG, "Không thể ghi file báo cáo NPU Spike: ${ex.message}")
            null
        }
    }

    companion object {
        private const val TAG = "BlindNavNpuSpike"
        const val MODELS_DIR_NAME = "models"
        const val REPORT_DIR_NAME = "benchmark_logs"
        const val DEFAULT_WARMUP_RUNS = 5
        const val DEFAULT_MEASURED_RUNS = 30
        const val DEFAULT_CPU_THREADS = 4
    }
}
