package com.blindnav.assist.onboarding

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.util.Log
import com.blindnav.assist.sensor.ImuTelemetry
import java.util.Locale

/** Trạng thái hiển thị trực tiếp của luồng Voice Onboarding (TV3 - Ngày 5 / Thứ 6). */
data class VoiceOnboardingState(
    val ttsReady: Boolean = false,
    val ttsLanguageNote: String = "Đang khởi tạo Text-to-Speech...",
    val bodyProfile: UserBodyProfile = UserProfileMath.fromHeightCm(UserProfileMath.DEFAULT_HEIGHT_CM),
    val alignmentActive: Boolean = false,
    val alignmentCompleted: Boolean = false,
    val guidanceState: AlignmentGuidanceState = AlignmentGuidanceState.IDLE,
    val holdElapsedMs: Long = 0L,
    val holdRequiredMs: Long = MountAlignmentAdvisor.DEFAULT_HOLD_STEADY_NS / 1_000_000L,
    val lastSpokenMessage: String = "Chưa phát hướng dẫn giọng nói."
)

/**
 * Bộ điều khiển Onboarding bằng giọng nói không cần nhìn màn hình (TV3 - Ngày 5 / Thứ 6).
 *
 * Lưu ý kiến trúc (theo Pipeline v4.1):
 * - Dùng `TextToSpeech` **CHỈ cho luồng thiết lập Onboarding** (đọc thông số `h_cam`/`L_step` và
 *   hướng dẫn chỉnh góc `pitch 10° ± 2°`, `|roll| ≤ 5°`).
 * - KHÔNG dùng `TextToSpeech` cho cảnh báo vật cản khẩn cấp (cảnh báo gấp dùng `SoundPool` ở Tuần 2).
 */
class VoiceOnboardingController(
    context: Context,
    private val onStateChanged: (VoiceOnboardingState) -> Unit
) {
    private val appContext = context.applicationContext
    private val preferences = OnboardingPreferences(appContext)
    private val alignmentAdvisor = MountAlignmentAdvisor()

    private var textToSpeech: TextToSpeech? = null

    @Volatile
    private var state: VoiceOnboardingState = VoiceOnboardingState(
        bodyProfile = preferences.loadBodyProfile(),
        alignmentCompleted = preferences.isAlignmentCompleted()
    )

    init {
        initTextToSpeech()
    }

    fun getState(): VoiceOnboardingState = state

    private fun initTextToSpeech() {
        try {
            textToSpeech = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val viLocale = Locale("vi", "VN")
                    val langResult = textToSpeech?.setLanguage(viLocale)
                    val note = when (langResult) {
                        TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED -> {
                            textToSpeech?.setLanguage(Locale.getDefault())
                            "TTS sẵn sàng (thiếu gói giọng vi-VN -> dùng ngôn ngữ mặc định)"
                        }

                        else -> "TTS tiếng Việt (vi-VN) sẵn sàng"
                    }
                    textToSpeech?.setSpeechRate(1.05f)
                    Log.d(TAG, "[ONBOARDING] $note")
                    updateState { it.copy(ttsReady = true, ttsLanguageNote = note) }
                } else {
                    Log.w(TAG, "[ONBOARDING] Khởi tạo TextToSpeech thất bại (status=$status)")
                    updateState {
                        it.copy(
                            ttsReady = false,
                            ttsLanguageNote = "TTS không khả dụng trên thiết bị này (vẫn hiển thị hướng dẫn trên màn hình)"
                        )
                    }
                }
            }
        } catch (ex: Throwable) {
            Log.w(TAG, "[ONBOARDING] Lỗi tạo TextToSpeech: ${ex.message}")
            updateState {
                it.copy(
                    ttsReady = false,
                    ttsLanguageNote = "TTS lỗi khởi tạo: ${ex.message}"
                )
            }
        }
    }

    /** Cập nhật chiều cao `H_user` (cm), lưu bền vững, tính `h_cam`/`L_step` và đọc xác nhận bằng giọng nói. */
    fun updateHeightCm(heightCm: Double, speakConfirmation: Boolean = true): UserBodyProfile {
        val profile = preferences.saveHeightCm(heightCm)
        val prompt = String.format(
            Locale.US,
            "Đã lưu chiều cao %.0f xăng ti mét. Chiều cao camera %.2f mét, bước chân %.2f mét.",
            profile.heightCm,
            profile.hCamMeters,
            profile.lStepMeters
        )
        updateState { it.copy(bodyProfile = profile) }
        if (speakConfirmation) {
            speak(prompt)
        }
        Log.d(
            TAG,
            String.format(
                Locale.US,
                "[ONBOARDING] Height=%.1fcm -> h_cam=%.3fm (%.1fcm), L_step=%.3fm (%.1fcm)",
                profile.heightCm,
                profile.hCamMeters,
                profile.hCamCm,
                profile.lStepMeters,
                profile.lStepCm
            )
        )
        return profile
    }

    /** Tăng hoặc giảm chiều cao nhanh theo bước (ví dụ ±1 cm) và đọc phản hồi cho người khiếm thị. */
    fun adjustHeightByCm(deltaCm: Double): UserBodyProfile {
        return updateHeightCm(state.bodyProfile.heightCm + deltaCm, speakConfirmation = true)
    }

    /** Xử lý kết quả nhận dạng giọng nói (`RecognizerIntent`) nhập chiều cao. */
    fun handleSpokenHeightResult(spokenCandidates: List<String>): Boolean {
        for (candidate in spokenCandidates) {
            val parsed = VoiceHeightParser.parseHeightCm(candidate)
            if (parsed != null) {
                updateHeightCm(parsed, speakConfirmation = true)
                return true
            }
        }
        speak("Không nghe rõ chiều cao. Vui lòng nói lại, ví dụ một mét bảy mươi hoặc một trăm bảy mươi.")
        return false
    }

    /** Tạo Intent gọi hộp thoại nhận dạng giọng nói tiếng Việt của hệ thống Android (không cần quyền nhạy cảm riêng). */
    fun createVoiceHeightIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Hãy nói chiều cao của bạn (ví dụ: 1 mét 70 hoặc 170)")
        }
    }

    /** Bắt đầu luồng căn góc đeo ngực bằng giọng nói dựa trên cảm biến IMU thật. */
    fun startAlignmentGuidance() {
        alignmentAdvisor.start()
        preferences.setAlignmentCompleted(false)
        val intro = "Bắt đầu căn góc đeo ngực. Hãy đeo điện thoại dọc trước ngực, tôi sẽ hướng dẫn chỉnh về 10 độ."
        updateState {
            it.copy(
                alignmentActive = true,
                alignmentCompleted = false,
                guidanceState = AlignmentGuidanceState.IDLE,
                holdElapsedMs = 0L
            )
        }
        speak(intro)
        Log.d(TAG, "[ONBOARDING] Bắt đầu căn góc bằng giọng nói (mục tiêu pitch 10°±2°, |roll|≤5°)")
    }

    /** Dừng luồng căn góc bằng giọng nói. */
    fun stopAlignmentGuidance() {
        alignmentAdvisor.stop()
        textToSpeech?.stop()
        updateState {
            it.copy(
                alignmentActive = false,
                guidanceState = AlignmentGuidanceState.IDLE,
                holdElapsedMs = 0L
            )
        }
        Log.d(TAG, "[ONBOARDING] Đã dừng luồng căn góc")
    }

    /** Nhận mẫu IMU đã qua Gait LPF và phát câu hướng dẫn khi cần. */
    fun onImuSample(imu: ImuTelemetry) {
        if (!alignmentAdvisor.isActive() || !imu.active || imu.sampleCount == 0L) return

        val eval = alignmentAdvisor.evaluate(
            pitchDeg = imu.filteredPitchDeg,
            rollDeg = imu.filteredRollDeg,
            timestampNs = imu.lastTimestampNs
        )

        if (eval.isCompleted) {
            preferences.setAlignmentCompleted(true)
            alignmentAdvisor.stop()
        }

        if (eval.shouldSpeakNow && eval.spokenPrompt.isNotBlank()) {
            speak(eval.spokenPrompt)
            Log.d(
                TAG,
                String.format(
                    Locale.US,
                    "[ONBOARDING] state=%s | pitch=%.2f° | roll=%.2f° | hold=%d/%dms | prompt='%s'",
                    eval.state.name,
                    imu.filteredPitchDeg,
                    imu.filteredRollDeg,
                    eval.holdElapsedMs,
                    eval.holdRequiredMs,
                    eval.spokenPrompt
                )
            )
        }

        updateState {
            it.copy(
                alignmentActive = alignmentAdvisor.isActive(),
                alignmentCompleted = eval.isCompleted || it.alignmentCompleted,
                guidanceState = eval.state,
                holdElapsedMs = eval.holdElapsedMs,
                holdRequiredMs = eval.holdRequiredMs
            )
        }
    }

    fun speak(message: String) {
        updateState { it.copy(lastSpokenMessage = message) }
        if (state.ttsReady) {
            try {
                textToSpeech?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "onboarding_${System.nanoTime()}")
            } catch (ex: Throwable) {
                Log.w(TAG, "[ONBOARDING] Lỗi phát TTS: ${ex.message}")
            }
        }
    }

    fun release() {
        alignmentAdvisor.stop()
        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (_: Throwable) {
        }
        textToSpeech = null
    }

    private fun updateState(transform: (VoiceOnboardingState) -> VoiceOnboardingState) {
        state = transform(state)
        onStateChanged(state)
    }

    companion object {
        private const val TAG = "BlindNavOnboarding"
    }
}
