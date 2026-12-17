package com.blindnav.assist.ml

import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import com.blindnav.assist.benchmark.BenchmarkDelegate
import com.blindnav.assist.benchmark.BenchmarkStats
import com.blindnav.assist.benchmark.DiscoveredModel
import com.blindnav.assist.benchmark.LiteRtNpuSpikeRunner
import com.blindnav.assist.benchmark.ModelFileOrigin
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import java.io.File
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Kết quả benchmark 1 file model YOLO26n COCO (416px hoặc 512px) bao gồm cả hậu xử lý NMS. */
data class YoloBenchmarkResult(
    val modelName: String,
    val origin: ModelFileOrigin,
    val inputLayout: String = "",
    val inputWidth: Int = 0,
    val inputHeight: Int = 0,
    val outputShape: String = "",
    val actualDelegate: BenchmarkDelegate = BenchmarkDelegate.CPU_XNNPACK,
    val fellBackToCpu: Boolean = false,
    val fallbackReason: String? = null,
    val warmupRuns: Int = 0,
    val measuredRuns: Int = 0,
    val meanMs: Double = 0.0,
    val p50Ms: Double = 0.0,
    val p95Ms: Double = 0.0,
    val fpsFromMean: Double = 0.0,
    val fpsFromP50: Double = 0.0,
    val meetsTarget15Fps: Boolean = false,
    val nativeHeapMb: Double = 0.0,
    val errorMessage: String? = null
)

/** Báo cáo so sánh FPS 416px vs 512px của YOLO26n COCO (TV3 - Ngày 4 / Thứ 5). */
data class YoloBenchmarkReport(
    val deviceSummary: String,
    val dropFolderPath: String,
    val discoveredYoloModels: List<DiscoveredModel>,
    val results: List<YoloBenchmarkResult>,
    val recommendedModelNote: String,
    val savedReportPath: String? = null
)

/**
 * Bộ benchmark thực tế cho `yolo26n_coco_{416,512}_fp32.tflite` từ TV1 (TV3 - Ngày 4 / Thứ 5).
 *
 * - Tự lọc các file YOLO Detection (`*yolo*.tflite` và KHÔNG chứa `depth`) trong `getExternalFilesDir("models")`
 *   và `assets/models/` để không lẫn với model Depth của TV2.
 * - Đo cả thời gian suy luận LiteRT + hậu xử lý `[1, 84, N]` + NMS nhẹ bằng `elapsedRealtimeNanos()`.
 * - So sánh trực tiếp FPS của 416px vs 512px với mục tiêu **`≥ 15 FPS`** và lưu báo cáo ra `benchmark_logs/`.
 */
class YoloBenchmarkRunner(
    private val context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val warmupRuns: Int = 5,
    private val measuredRuns: Int = 30
) {

    fun getExternalModelsDir(): File {
        val dir = File(context.getExternalFilesDir(null), LiteRtNpuSpikeRunner.MODELS_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Tìm các file `.tflite` YOLO Detection (loại trừ file `*depth*`). */
    fun discoverYoloDetectionModels(): List<DiscoveredModel> {
        val all = LiteRtNpuSpikeRunner(context, clock).discoverModels()
        return all.filter { m ->
            val lower = m.name.lowercase(Locale.US)
            lower.contains("yolo") && !lower.contains("depth")
        }
    }

    fun runAllYoloBenchmarks(): YoloBenchmarkReport {
        val deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})"
        val dropPath = getExternalModelsDir().absolutePath
        val models = discoverYoloDetectionModels()

        if (models.isEmpty()) {
            Log.d(TAG, "[YOLO_BENCH] Chưa tìm thấy file yolo26n_coco_{416,512}_fp32.tflite tại $dropPath")
            return YoloBenchmarkReport(
                deviceSummary = deviceInfo,
                dropFolderPath = dropPath,
                discoveredYoloModels = emptyList(),
                results = emptyList(),
                recommendedModelNote = "Chờ TV1 bàn giao yolo26n_coco_416_fp32.tflite & yolo26n_coco_512_fp32.tflite (không giả lập số FPS)."
            )
        }

        val results = models.map { benchmarkOne(it) }
        val recommendation = buildRecommendation(results)
        val savedPath = saveReport(deviceInfo, results, recommendation)

        return YoloBenchmarkReport(
            deviceSummary = deviceInfo,
            dropFolderPath = dropPath,
            discoveredYoloModels = models,
            results = results,
            recommendedModelNote = recommendation,
            savedReportPath = savedPath
        )
    }

    private fun benchmarkOne(model: DiscoveredModel): YoloBenchmarkResult {
        return try {
            val buffer = loadMappedBuffer(model)
            Yolo26nLiteRtDetector.create(modelName = model.name, modelBuffer = buffer, preferGpu = true).use { detector ->
                val spec = detector.inputSpec
                // Tạo khung ảnh tổng hợp cố định để đo ổn định tốc độ inference + hậu xử lý NMS.
                val syntheticPixels = IntArray(spec.width * spec.height) { idx ->
                    val v = idx and 0xFF
                    (0xFF shl 24) or (v shl 16) or ((v xor 0x55) shl 8) or (v xor 0xAA)
                }
                detector.updateInputPixels(syntheticPixels)

                repeat(warmupRuns) { w ->
                    detector.detect(frameId = w.toLong(), timestampNs = clock.elapsedRealtimeNanos())
                }

                val latenciesMs = ArrayList<Double>(measuredRuns)
                repeat(measuredRuns) { step ->
                    val t0 = clock.elapsedRealtimeNanos()
                    detector.detect(frameId = step.toLong(), timestampNs = t0)
                    val t1 = clock.elapsedRealtimeNanos()
                    latenciesMs.add((t1 - t0).toDouble() / 1_000_000.0)
                }

                val mean = latenciesMs.average()
                val p50 = BenchmarkStats.percentile(latenciesMs, 50.0)
                val p95 = BenchmarkStats.percentile(latenciesMs, 95.0)
                val fpsMean = if (mean > 0.0) 1000.0 / mean else 0.0
                val fpsP50 = if (p50 > 0.0) 1000.0 / p50 else 0.0
                val heapMb = Debug.getNativeHeapAllocatedSize().toDouble() / (1024.0 * 1024.0)

                val res = YoloBenchmarkResult(
                    modelName = model.name,
                    origin = model.origin,
                    inputLayout = spec.layout.name,
                    inputWidth = spec.width,
                    inputHeight = spec.height,
                    outputShape = detector.outputShape.contentToString(),
                    actualDelegate = detector.activeDelegate,
                    fellBackToCpu = detector.fellBackToCpu,
                    fallbackReason = detector.fallbackReason,
                    warmupRuns = warmupRuns,
                    measuredRuns = measuredRuns,
                    meanMs = mean,
                    p50Ms = p50,
                    p95Ms = p95,
                    fpsFromMean = fpsMean,
                    fpsFromP50 = fpsP50,
                    meetsTarget15Fps = fpsMean >= TARGET_MIN_FPS,
                    nativeHeapMb = heapMb
                )
                Log.d(TAG, formatSummary(res))
                res
            }
        } catch (ex: Throwable) {
            Log.e(TAG, "[YOLO_BENCH] Lỗi chạy ${model.name}", ex)
            YoloBenchmarkResult(
                modelName = model.name,
                origin = model.origin,
                errorMessage = "${ex.javaClass.simpleName}: ${ex.message}"
            )
        }
    }

    private fun loadMappedBuffer(model: DiscoveredModel): MappedByteBuffer {
        return when (model.origin) {
            ModelFileOrigin.EXTERNAL_APP_DIR -> {
                val file = requireNotNull(model.file)
                FileInputStream(file).use { fis ->
                    fis.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
                }
            }

            ModelFileOrigin.APK_ASSETS -> {
                val path = requireNotNull(model.assetPath)
                context.assets.openFd(path).use { afd ->
                    FileInputStream(afd.fileDescriptor).use { fis ->
                        fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                    }
                }
            }
        }
    }

    private fun saveReport(
        deviceInfo: String,
        results: List<YoloBenchmarkResult>,
        recommendation: String
    ): String? {
        return try {
            val outDir = File(context.getExternalFilesDir(null), LiteRtNpuSpikeRunner.REPORT_DIR_NAME)
            if (!outDir.exists()) outDir.mkdirs()
            val outFile = File(outDir, "yolo_416_vs_512_${System.currentTimeMillis()}.txt")
            val text = buildString {
                appendLine("=== BÁO CÁO BENCHMARK YOLO26n COCO 416 vs 512 (TV3 - THỨ 5) ===")
                appendLine("Device: $deviceInfo")
                appendLine("Config: warmup=$warmupRuns, measured=$measuredRuns, target >= ${TARGET_MIN_FPS} FPS")
                appendLine()
                results.forEach { appendLine(formatSummary(it)) }
                appendLine()
                appendLine("Đề xuất imgsz: $recommendation")
            }
            outFile.writeText(text)
            outFile.absolutePath
        } catch (ex: Exception) {
            Log.w(TAG, "Không thể lưu báo cáo YOLO: ${ex.message}")
            null
        }
    }

    companion object {
        private const val TAG = "BlindNavYoloBench"
        const val TARGET_MIN_FPS: Double = 15.0

        fun buildRecommendation(results: List<YoloBenchmarkResult>): String {
            val valid = results.filter { it.errorMessage == null && it.measuredRuns > 0 }
            if (valid.isEmpty()) return "Chưa có kết quả đo hợp lệ."
            val passing = valid.filter { it.meetsTarget15Fps }.sortedByDescending { it.inputWidth }
            return if (passing.isNotEmpty()) {
                val best = passing.first()
                "Ưu tiên ${best.modelName} (${best.inputWidth}px, ${String.format(Locale.US, "%.1f", best.fpsFromMean)} FPS ≥ 15 FPS)."
            } else {
                val fastest = valid.maxByOrNull { it.fpsFromMean }!!
                "Chưa model nào đạt 15 FPS (nhanh nhất: ${fastest.modelName} = ${String.format(Locale.US, "%.1f", fastest.fpsFromMean)} FPS) — báo TV1 cân nhắc 416px/INT8 hoặc YOLO11n dự phòng."
            }
        }

        fun formatSummary(r: YoloBenchmarkResult): String {
            if (r.errorMessage != null) {
                return "[YOLO_BENCH] ${r.modelName} | ERROR: ${r.errorMessage}"
            }
            val fb = if (r.fellBackToCpu) " | FALLBACK_CPU(${r.fallbackReason ?: "GPU unsupported"})" else ""
            val passStr = if (r.meetsTarget15Fps) "ĐẠT ≥15 FPS" else "CHƯA ĐẠT 15 FPS"
            return String.format(
                Locale.US,
                "[YOLO_BENCH] %s | %s %dx%d -> out=%s | %s%s | FPS=%.1f (P50=%.2fms, P95=%.2fms, mean=%.2fms) | heap=%.1fMB | %s",
                r.modelName,
                r.inputLayout,
                r.inputWidth,
                r.inputHeight,
                r.outputShape,
                r.actualDelegate.label,
                fb,
                r.fpsFromMean,
                r.p50Ms,
                r.p95Ms,
                r.meanMs,
                r.nativeHeapMb,
                passStr
            )
        }
    }
}
