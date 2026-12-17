package com.blindnav.assist.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho [BenchmarkStats] (P50/P95, đánh giá ngưỡng Gate 1 và định dạng báo cáo NPU Spike).
 */
class BenchmarkStatsTest {

    @Test
    fun percentile_computesP50AndP95Accurately() {
        val samples = (1..20).map { it.toDouble() * 10.0 } // 10, 20, ..., 200 ms
        assertEquals(100.0, BenchmarkStats.percentile(samples, 50.0), 0.001)
        assertEquals(190.0, BenchmarkStats.percentile(samples, 95.0), 0.001)
    }

    @Test
    fun evaluateGate1_appliesExactThresholds_150msAnd300ms() {
        assertEquals(Gate1Decision.PASS_PLAN_A, BenchmarkStats.evaluateGate1(92.4))
        assertEquals(Gate1Decision.PASS_PLAN_A, BenchmarkStats.evaluateGate1(150.0))
        assertEquals(Gate1Decision.FAIL_ACTIVATE_PLAN_B, BenchmarkStats.evaluateGate1(150.1))
        assertEquals(Gate1Decision.FAIL_ACTIVATE_PLAN_B, BenchmarkStats.evaluateGate1(300.0))
        assertEquals(Gate1Decision.FAIL_OUTDOOR_GEOMETRY_ONLY, BenchmarkStats.evaluateGate1(305.0))
    }

    @Test
    fun formatSummary_includesFallbackCpuNoteAndGateDecision() {
        val result = DepthBenchmarkResult(
            modelName = "depth_anything_v2_metric_small_308.tflite",
            origin = ModelFileOrigin.EXTERNAL_APP_DIR,
            actualDelegate = BenchmarkDelegate.CPU_FALLBACK,
            fellBackToCpu = true,
            fallbackReason = "Unsupported op GELU",
            inputShape = "[1, 3, 308, 308]",
            inputDataType = "FLOAT32",
            outputShape = "[1, 308, 308]",
            outputDataType = "FLOAT32",
            warmupRuns = 5,
            measuredRuns = 30,
            p50Ms = 140.5,
            p95Ms = 162.8,
            meanMs = 143.2,
            minMs = 132.0,
            maxMs = 168.4,
            nativeHeapMb = 95.3,
            gate1Decision = Gate1Decision.FAIL_ACTIVATE_PLAN_B,
            completedTimestampNs = 123_456_789L
        )

        val line = BenchmarkStats.formatSummary(result)
        assertTrue(line.contains("[NPU_SPIKE]"))
        assertTrue(line.contains("depth_anything_v2_metric_small_308.tflite"))
        assertTrue(line.contains("FALLBACK_CPU(Unsupported op GELU)"))
        assertTrue(line.contains("P50=140.50ms"))
        assertTrue(line.contains("P95=162.80ms"))
        assertTrue(line.contains("Plan B"))
    }
}
