package com.blindnav.assist.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho luồng Voice Onboarding (TV3 - Ngày 5 / Thứ 6):
 * - Công thức `h_cam = 0.74 * H_user` và `L_step = 0.415 * H_user` ([UserProfileMath]).
 * - Phân tích câu nói chiều cao tiếng Việt ([VoiceHeightParser]).
 * - Máy trạng thái căn góc không nhìn màn hình `10° ± 2°`, `|roll| ≤ 5°` + giữ yên 2s ([MountAlignmentAdvisor]).
 */
class VoiceOnboardingTest {

    @Test
    fun userProfileMath_computesExactHCamAndLStep() {
        val profile = UserProfileMath.fromHeightCm(170.0)
        assertEquals(170.0, profile.heightCm, 1e-4)
        assertEquals(1.70, profile.heightMeters, 1e-4)
        assertEquals(1.258, profile.hCamMeters, 1e-4)
        assertEquals(125.8, profile.hCamCm, 1e-3)
        assertEquals(0.7055, profile.lStepMeters, 1e-4)
        assertEquals(70.55, profile.lStepCm, 1e-2)

        // Kiểm tra kẹp biên an toàn [100, 230] cm
        assertEquals(100.0, UserProfileMath.fromHeightCm(50.0).heightCm, 1e-4)
        assertEquals(230.0, UserProfileMath.fromHeightCm(300.0).heightCm, 1e-4)
    }

    @Test
    fun voiceHeightParser_parsesVietnameseSpokenAndTypedFormats() {
        assertEquals(170.0, VoiceHeightParser.parseHeightCm("170")!!, 1e-4)
        assertEquals(168.0, VoiceHeightParser.parseHeightCm("1m68")!!, 1e-4)
        assertEquals(172.0, VoiceHeightParser.parseHeightCm("1 mét 72")!!, 1e-4)
        assertEquals(169.0, VoiceHeightParser.parseHeightCm("1.69 m")!!, 1e-4)
        assertEquals(170.0, VoiceHeightParser.parseHeightCm("1,7 m")!!, 1e-4)
        assertEquals(170.0, VoiceHeightParser.parseHeightCm("một mét bảy mươi")!!, 1e-4)
        assertEquals(165.0, VoiceHeightParser.parseHeightCm("một mét sáu lăm")!!, 1e-4)
        assertNull(VoiceHeightParser.parseHeightCm("xin chào"))
    }

    @Test
    fun mountAlignmentAdvisor_guidesRollPitchAndConfirmsAfter2SecondsSteady() {
        val advisor = MountAlignmentAdvisor(
            holdSteadyNs = 2_000_000_000L,
            repeatCooldownNs = 2_200_000_000L
        )
        advisor.start()

        // 1. Nghiêng phải (roll = +8°) -> yêu cầu xoay sang trái ngay lập tức
        val e1 = advisor.evaluate(pitchDeg = 10.0, rollDeg = 8.0, timestampNs = 1_000_000_000L)
        assertEquals(AlignmentGuidanceState.TILT_ROLL_LEFT, e1.state)
        assertTrue(e1.shouldSpeakNow)
        assertFalse(e1.isCompleted)

        // 2. Roll chuẩn nhưng pitch nhỏ (4°) -> yêu cầu cúi xuống
        val e2 = advisor.evaluate(pitchDeg = 4.0, rollDeg = 1.0, timestampNs = 1_500_000_000L)
        assertEquals(AlignmentGuidanceState.PITCH_DOWN, e2.state)
        assertTrue(e2.shouldSpeakNow)

        // 3. Cùng trạng thái PITCH_DOWN trong vòng 500 ms -> cooldown chưa hết, không spam giọng
        val e3 = advisor.evaluate(pitchDeg = 5.0, rollDeg = 1.0, timestampNs = 2_000_000_000L)
        assertEquals(AlignmentGuidanceState.PITCH_DOWN, e3.state)
        assertFalse(e3.shouldSpeakNow)

        // 4. Vào đúng vùng mục tiêu (pitch = 10.2°, roll = -1.5°) -> bắt đầu đếm giữ yên 2s
        val e4 = advisor.evaluate(pitchDeg = 10.2, rollDeg = -1.5, timestampNs = 3_000_000_000L)
        assertEquals(AlignmentGuidanceState.HOLDING_STEADY, e4.state)
        assertTrue(e4.shouldSpeakNow)
        assertEquals(0L, e4.holdElapsedMs)
        assertFalse(e4.isCompleted)

        // 5. Giữ yên được 1.0 giây -> chưa hoàn tất
        val e5 = advisor.evaluate(pitchDeg = 9.8, rollDeg = -1.0, timestampNs = 4_000_000_000L)
        assertEquals(AlignmentGuidanceState.HOLDING_STEADY, e5.state)
        assertEquals(1000L, e5.holdElapsedMs)
        assertFalse(e5.isCompleted)

        // 6. Đủ 2.0 giây giữ yên -> xác nhận hoàn tất & phát câu hoàn tất 1 lần
        val e6 = advisor.evaluate(pitchDeg = 10.0, rollDeg = 0.2, timestampNs = 5_000_000_000L)
        assertEquals(AlignmentGuidanceState.ALIGNED_CONFIRMED, e6.state)
        assertTrue(e6.shouldSpeakNow)
        assertTrue(e6.isCompleted)
    }
}
