package com.blindnav.assist.feedback

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import vn.blindnav.core.HapticPattern

/**
 * Thông số mẫu rung chuẩn tách thuần Kotlin để Unit Test kiểm chứng (TV3 - Final Sprint):
 * - `HIGH`:      1 nhịp (100 ms)
 * - `CRITICAL`:  3 nhịp nhanh (80-50-80-50-100 ms)
 * - `FAIL_SAFE`: 1 nhịp dài 400 ms (bắt buộc không im lặng khi hệ thống lỗi)
 */
object HapticPatterns {
    val HIGH_TIMINGS_MS: LongArray = longArrayOf(0L, 100L)
    val HIGH_AMPLITUDES: IntArray = intArrayOf(0, 190)

    val CRITICAL_TIMINGS_MS: LongArray = longArrayOf(0L, 80L, 50L, 80L, 50L, 100L)
    val CRITICAL_AMPLITUDES: IntArray = intArrayOf(0, 255, 0, 255, 0, 255)

    const val FAIL_SAFE_DURATION_MS: Long = 400L
    const val FAIL_SAFE_AMPLITUDE: Int = 255
}

/**
 * Bộ điều khiển phản hồi rung Haptic (độ trễ ~20 ms) cho 3 mức cảnh báo của `BlindNavCoreEngine`.
 */
class HapticFeedbackController(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun hasVibrator(): Boolean = vibrator?.hasVibrator() == true

    /** Phát mẫu rung tương ứng [pattern]; nếu [interruptCurrent] = true sẽ hủy rung cũ ngay lập tức. */
    fun play(pattern: HapticPattern, interruptCurrent: Boolean = false) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator() || pattern == HapticPattern.NONE) return

        try {
            if (interruptCurrent) {
                vib.cancel()
            }
            val effect = when (pattern) {
                HapticPattern.HIGH -> VibrationEffect.createWaveform(
                    HapticPatterns.HIGH_TIMINGS_MS,
                    HapticPatterns.HIGH_AMPLITUDES,
                    -1
                )

                HapticPattern.CRITICAL -> VibrationEffect.createWaveform(
                    HapticPatterns.CRITICAL_TIMINGS_MS,
                    HapticPatterns.CRITICAL_AMPLITUDES,
                    -1
                )

                HapticPattern.FAIL_SAFE -> VibrationEffect.createOneShot(
                    HapticPatterns.FAIL_SAFE_DURATION_MS,
                    HapticPatterns.FAIL_SAFE_AMPLITUDE
                )

                HapticPattern.NONE -> return
            }
            vib.vibrate(effect)
            Log.d(TAG, "[HAPTIC] Played pattern=${pattern.name} (interrupt=$interruptCurrent)")
        } catch (ex: Throwable) {
            Log.w(TAG, "[HAPTIC] Không thể rung thiết bị: ${ex.message}")
        }
    }

    fun cancel() {
        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "BlindNavHaptic"
    }
}
