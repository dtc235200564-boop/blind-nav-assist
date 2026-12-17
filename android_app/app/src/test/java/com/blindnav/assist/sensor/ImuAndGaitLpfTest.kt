package com.blindnav.assist.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Kiểm thử đơn vị cho [ChestOrientationMath] và [GaitLowPassFilter] (TV3 - Ngày 4 / Thứ 5).
 */
class ImuAndGaitLpfTest {

    @Test
    fun chestOrientationMath_uprightAnd10DegDownwardPitch_areExact() {
        // Thẳng đứng hoàn toàn: up = (0, 1, 0) => pitch = 0°, roll = 0°
        val upright = ChestOrientationMath.fromUpVector(0.0, 1.0, 0.0)
        assertEquals(0.0, upright.pitchDeg, 1e-4)
        assertEquals(0.0, upright.rollDeg, 1e-4)
        assertFalse(upright.isWithinMountTarget)

        // Camera sau chúc xuống 10° => up = (0, cos(10°), sin(10°)) => pitch = +10°, roll = 0°
        val rad10 = 10.0 * PI / 180.0
        val tilted10 = ChestOrientationMath.fromUpVector(0.0, cos(rad10), sin(rad10))
        assertEquals(10.0, tilted10.pitchDeg, 1e-3)
        assertEquals(0.0, tilted10.rollDeg, 1e-3)
        assertTrue("Góc 10°, roll 0° phải nằm trong vùng mục tiêu 10° ± 2°", tilted10.isWithinMountTarget)

        // Nghiêng phải quá mức (roll > 5°) => ngoài vùng mục tiêu
        val radRoll8 = 8.0 * PI / 180.0
        val rolled = ChestOrientationMath.fromUpVector(-sin(radRoll8), cos(radRoll8), sin(rad10))
        assertTrue(rolled.rollDeg > 5.0)
        assertFalse(rolled.isWithinMountTarget)
    }

    @Test
    fun gaitLowPassFilter_attenuates2HzWalkingOscillation_aroundMean10Deg() {
        val filter = GaitLowPassFilter(cutoffHz = 1.5)
        val sampleRateHz = 50.0
        val dtNs = (1_000_000_000.0 / sampleRateHz).toLong()

        var tsNs = 1_000_000_000L
        var maxRawDeviation = 0.0
        var maxFilteredDeviationSteady = 0.0

        // Mô phỏng 3 giây đi bộ: pitch trung bình 10° + dao động nhịp bước ±4° ở 2.0 Hz
        for (i in 0 until 150) {
            val tSec = i / sampleRateHz
            val rawPitch = 10.0 + 4.0 * sin(2.0 * PI * 2.0 * tSec)
            val filtered = filter.filter(ChestOrientation(rawPitch, 0.0), tsNs)
            tsNs += dtNs

            if (i >= 50) { // sau giai đoạn quá độ 1 giây đầu
                maxRawDeviation = maxOf(maxRawDeviation, kotlin.math.abs(rawPitch - 10.0))
                maxFilteredDeviationSteady = maxOf(
                    maxFilteredDeviationSteady,
                    kotlin.math.abs(filtered.pitchDeg - 10.0)
                )
            }
        }

        // Ở 2.0 Hz với fc = 1.5 Hz, biên độ lý thuyết giảm còn ~1 / sqrt(1 + (2/1.5)^2) = 0.6x
        assertTrue(
            "Gait LPF phải giảm biên độ dao động 2 Hz (raw=$maxRawDeviation, filtered=$maxFilteredDeviationSteady)",
            maxFilteredDeviationSteady < maxRawDeviation * 0.75
        )
        assertTrue(filter.nominalDelayMs in 90.0..120.0)
    }
}
