package com.blindnav.assist.benchmark

import java.util.Locale
import kotlin.math.ceil

/**
 * Kết luận sơ bộ theo đúng ngưỡng Gate 1 trong tài liệu Pipeline v4.1 & `nhiem_vu_tuan_1_synced.docx`:
 * - `L_P95 <= 150 ms`: Đạt Gate 1 -> giữ Plan A.
 * - `150 ms < L_P95 <= 300 ms`: Vượt Gate 1 -> kích hoạt Plan B (FastDepth In / Depth 2–3 FPS Out).
 * - `L_P95 > 300 ms`: Ngoài trời chỉ dùng hình học.
 */
enum class Gate1Decision(val label: String) {
    PASS_PLAN_A("ĐẠT GATE 1 (≤ 150 ms) — Giữ Plan A"),
    FAIL_ACTIVATE_PLAN_B("VƯỢT 150 ms — Chuyển Plan B (FastDepth In / 2–3 FPS Out)"),
    FAIL_OUTDOOR_GEOMETRY_ONLY("VƯỢT 300 ms — Ngoài trời chỉ dùng hình học"),
    ERROR("LỖI CHẠY BENCHMARK")
}

/** Delegate thực tế được LiteRT dùng trong phiên đo NPU Spike. */
enum class BenchmarkDelegate(val label: String) {
    GPU("GPU Delegate"),
    CPU_FALLBACK("CPU XNNPACK (4 threads — Fallback từ GPU)"),
    CPU_XNNPACK("CPU XNNPACK (4 threads)")
}

/** Nguồn tìm thấy file model `.tflite` trên máy test. */
enum class ModelFileOrigin(val label: String) {
    EXTERNAL_APP_DIR("External App Dir (adb push)"),
    APK_ASSETS("APK assets/models/")
}

/** Kết quả đo NPU Spike cho 1 file model `.tflite`. */
data class DepthBenchmarkResult(
    val modelName: String,
    val origin: ModelFileOrigin,
    val actualDelegate: BenchmarkDelegate,
    val fellBackToCpu: Boolean,
    val fallbackReason: String? = null,
    val inputShape: String = "",
    val inputDataType: String = "",
    val outputShape: String = "",
    val outputDataType: String = "",
    val warmupRuns: Int = 0,
    val measuredRuns: Int = 0,
    val p50Ms: Double = 0.0,
    val p95Ms: Double = 0.0,
    val meanMs: Double = 0.0,
    val minMs: Double = 0.0,
    val maxMs: Double = 0.0,
    val nativeHeapMb: Double = 0.0,
    val gate1Decision: Gate1Decision = Gate1Decision.ERROR,
    val completedTimestampNs: Long = 0L,
    val errorMessage: String? = null
)

/**
 * Các hàm thống kê thuần Kotlin cho NPU Spike (P50, P95, phân loại Gate 1, định dạng báo cáo).
 * Tách khỏi Android SDK để kiểm thử đơn vị (Unit Test) đầy đủ trên JVM.
 */
object BenchmarkStats {

    const val GATE1_PASS_LIMIT_MS: Double = 150.0
    const val PLAN_B_MAX_OUTDOOR_LIMIT_MS: Double = 300.0

    /**
     * Tính phân vị (ví dụ `50.0` cho P50, `95.0` cho P95) theo quy tắc nearest-rank chuẩn.
     */
    fun percentile(samplesMs: List<Double>, p: Double): Double {
        require(samplesMs.isNotEmpty()) { "Danh sách mẫu đo không được rỗng" }
        require(p in 0.0..100.0) { "Phân vị p phải nằm trong [0, 100]" }

        val sorted = samplesMs.sorted()
        if (p == 0.0) return sorted.first()
        val rank = ceil((p / 100.0) * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /** Đánh giá quyết định Gate 1 dựa trên độ trễ `L_P95` (ms). */
    fun evaluateGate1(p95Ms: Double): Gate1Decision {
        return when {
            p95Ms <= GATE1_PASS_LIMIT_MS -> Gate1Decision.PASS_PLAN_A
            p95Ms <= PLAN_B_MAX_OUTDOOR_LIMIT_MS -> Gate1Decision.FAIL_ACTIVATE_PLAN_B
            else -> Gate1Decision.FAIL_OUTDOOR_GEOMETRY_ONLY
        }
    }

    /** Định dạng kết quả gọn cho Logcat & biểu mẫu họp Gate 1 chiều Chủ Nhật. */
    fun formatSummary(result: DepthBenchmarkResult): String {
        if (result.errorMessage != null && result.measuredRuns == 0) {
            return "[NPU_SPIKE] ${result.modelName} | ERROR: ${result.errorMessage}"
        }
        val fallbackNote = if (result.fellBackToCpu) {
            " | FALLBACK_CPU(${result.fallbackReason ?: "GPU unsupported"})"
        } else {
            ""
        }
        return String.format(
            Locale.US,
            "[NPU_SPIKE] %s | in=%s(%s) -> out=%s(%s) | delegate=%s%s | " +
                "P50=%.2fms | P95=%.2fms | mean=%.2fms (min=%.2f, max=%.2f, n=%d) | " +
                "nativeHeap=%.1fMB | %s",
            result.modelName,
            result.inputShape,
            result.inputDataType,
            result.outputShape,
            result.outputDataType,
            result.actualDelegate.label,
            fallbackNote,
            result.p50Ms,
            result.p95Ms,
            result.meanMs,
            result.minMs,
            result.maxMs,
            result.measuredRuns,
            result.nativeHeapMb,
            result.gate1Decision.label
        )
    }
}
