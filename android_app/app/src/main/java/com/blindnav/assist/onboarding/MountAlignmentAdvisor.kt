package com.blindnav.assist.onboarding

import com.blindnav.assist.sensor.ChestOrientation
import kotlin.math.abs

/** Trạng thái hướng dẫn căn góc đeo ngực bằng giọng nói (TV3 - Ngày 5 / Thứ 6). */
enum class AlignmentGuidanceState(val voicePrompt: String, val shortLabel: String) {
    IDLE(
        voicePrompt = "",
        shortLabel = "Chưa bật căn góc"
    ),
    TILT_ROLL_LEFT(
        voicePrompt = "Máy đang nghiêng phải, hãy xoay nhẹ sang trái.",
        shortLabel = "Nghiêng phải -> xoay nhẹ sang TRÁI"
    ),
    TILT_ROLL_RIGHT(
        voicePrompt = "Máy đang nghiêng trái, hãy xoay nhẹ sang phải.",
        shortLabel = "Nghiêng trái -> xoay nhẹ sang PHẢI"
    ),
    PITCH_DOWN(
        voicePrompt = "Camera đang ngẩng lên, hãy cúi nhẹ điện thoại xuống.",
        shortLabel = "Pitch quá nhỏ (< 8°) -> CÚI nhẹ xuống"
    ),
    PITCH_UP(
        voicePrompt = "Camera đang chúi quá sâu, hãy nâng nhẹ điện thoại lên.",
        shortLabel = "Pitch quá lớn (> 12°) -> NÂNG nhẹ lên"
    ),
    HOLDING_STEADY(
        voicePrompt = "Đúng góc rồi, giữ yên hai giây.",
        shortLabel = "ĐÚNG GÓC (10°±2°, |roll|≤5°) — đang giữ yên..."
    ),
    ALIGNED_CONFIRMED(
        voicePrompt = "Hoàn tất căn chỉnh! Góc đã chuẩn, hệ thống sẵn sàng.",
        shortLabel = "HOÀN TẤT CĂN CHỈNH (ĐẠT CHUẨN 10° ± 2°)"
    )
}

/** Kết quả đánh giá 1 mẫu IMU trong luồng Voice Onboarding. */
data class AlignmentEvaluation(
    val state: AlignmentGuidanceState,
    val shouldSpeakNow: Boolean,
    val spokenPrompt: String,
    val holdElapsedMs: Long,
    val holdRequiredMs: Long,
    val isCompleted: Boolean
)

/**
 * Máy trạng thái hướng dẫn chỉnh góc máy bằng giọng nói không cần nhìn màn hình (TV3 - Ngày 5 / Thứ 6).
 *
 * Quy tắc an toàn & trải nghiệm mắt-không-nhìn (Eyes-Free):
 * - Ưu tiên chỉnh `roll` về `|roll| ≤ 5°` trước, sau đó chỉnh `pitch` về `10° ± 2°` (`[8°, 12°]`).
 * - Khi vào đúng vùng mục tiêu, yêu cầu giữ yên liên tục `holdSteadyNs = 2.0s` mới xác nhận hoàn tất,
 *   tránh báo xong giả khi người dùng lướt tay ngang qua góc 10°.
 * - Kiểm soát thời gian nghỉ giữa 2 lần phát giọng (`repeatCooldownNs = 2.2s`), nhưng phát ngay khi đổi hướng dẫn.
 */
class MountAlignmentAdvisor(
    private val holdSteadyNs: Long = DEFAULT_HOLD_STEADY_NS,
    private val repeatCooldownNs: Long = DEFAULT_REPEAT_COOLDOWN_NS
) {
    private var active: Boolean = false
    private var completed: Boolean = false
    private var currentState: AlignmentGuidanceState = AlignmentGuidanceState.IDLE
    private var steadyStartNs: Long = -1L
    private var lastSpokenNs: Long = -1L
    private var lastSpokenState: AlignmentGuidanceState = AlignmentGuidanceState.IDLE

    fun start() {
        active = true
        completed = false
        currentState = AlignmentGuidanceState.IDLE
        steadyStartNs = -1L
        lastSpokenNs = -1L
        lastSpokenState = AlignmentGuidanceState.IDLE
    }

    fun stop() {
        active = false
        completed = false
        currentState = AlignmentGuidanceState.IDLE
        steadyStartNs = -1L
    }

    fun isActive(): Boolean = active

    fun isCompleted(): Boolean = completed

    fun evaluate(pitchDeg: Double, rollDeg: Double, timestampNs: Long): AlignmentEvaluation {
        if (!active) {
            return AlignmentEvaluation(
                state = AlignmentGuidanceState.IDLE,
                shouldSpeakNow = false,
                spokenPrompt = "",
                holdElapsedMs = 0L,
                holdRequiredMs = holdSteadyNs / 1_000_000L,
                isCompleted = false
            )
        }

        if (completed) {
            return AlignmentEvaluation(
                state = AlignmentGuidanceState.ALIGNED_CONFIRMED,
                shouldSpeakNow = false,
                spokenPrompt = AlignmentGuidanceState.ALIGNED_CONFIRMED.voicePrompt,
                holdElapsedMs = holdSteadyNs / 1_000_000L,
                holdRequiredMs = holdSteadyNs / 1_000_000L,
                isCompleted = true
            )
        }

        val targetState = classifyOrientation(pitchDeg, rollDeg)
        val holdElapsedNs: Long

        val resolvedState = if (targetState == AlignmentGuidanceState.HOLDING_STEADY) {
            if (steadyStartNs < 0L) {
                steadyStartNs = timestampNs
            }
            holdElapsedNs = (timestampNs - steadyStartNs).coerceAtLeast(0L)
            if (holdElapsedNs >= holdSteadyNs) {
                completed = true
                AlignmentGuidanceState.ALIGNED_CONFIRMED
            } else {
                AlignmentGuidanceState.HOLDING_STEADY
            }
        } else {
            steadyStartNs = -1L
            holdElapsedNs = 0L
            targetState
        }

        val stateChanged = resolvedState != lastSpokenState
        val cooldownElapsed = lastSpokenNs < 0L || (timestampNs - lastSpokenNs) >= repeatCooldownNs
        val shouldSpeak = when {
            resolvedState == AlignmentGuidanceState.ALIGNED_CONFIRMED -> stateChanged
            stateChanged -> true
            else -> cooldownElapsed
        }

        currentState = resolvedState
        if (shouldSpeak) {
            lastSpokenNs = timestampNs
            lastSpokenState = resolvedState
        }

        return AlignmentEvaluation(
            state = resolvedState,
            shouldSpeakNow = shouldSpeak,
            spokenPrompt = resolvedState.voicePrompt,
            holdElapsedMs = holdElapsedNs / 1_000_000L,
            holdRequiredMs = holdSteadyNs / 1_000_000L,
            isCompleted = completed
        )
    }

    private fun classifyOrientation(pitchDeg: Double, rollDeg: Double): AlignmentGuidanceState {
        return when {
            rollDeg > ChestOrientation.TARGET_MAX_ABS_ROLL_DEG -> AlignmentGuidanceState.TILT_ROLL_LEFT
            rollDeg < -ChestOrientation.TARGET_MAX_ABS_ROLL_DEG -> AlignmentGuidanceState.TILT_ROLL_RIGHT
            pitchDeg < ChestOrientation.TARGET_PITCH_MIN_DEG -> AlignmentGuidanceState.PITCH_DOWN
            pitchDeg > ChestOrientation.TARGET_PITCH_MAX_DEG -> AlignmentGuidanceState.PITCH_UP
            else -> AlignmentGuidanceState.HOLDING_STEADY
        }
    }

    companion object {
        const val DEFAULT_HOLD_STEADY_NS: Long = 2_000_000_000L // 2.0 giây giữ yên
        const val DEFAULT_REPEAT_COOLDOWN_NS: Long = 2_200_000_000L // 2.2 giây nhắc lại
    }
}
