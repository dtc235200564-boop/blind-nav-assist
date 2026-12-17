package com.blindnav.assist.onboarding

import kotlin.math.roundToInt

/**
 * Hồ sơ nhân trắc học của người dùng tính từ chiều cao `H_user` trong Onboarding (TV3 - Ngày 5 / Thứ 6).
 *
 * Công thức chuẩn theo tài liệu Pipeline v4.1 & `nhiem_vu_tuan_1_synced.docx`:
 * - Chiều cao đặt camera trước ngực: `h_cam = 0.74 * H_user` (mét).
 * - Độ dài bước chân ước lượng:      `L_step = 0.415 * H_user` (mét).
 */
data class UserBodyProfile(
    val heightCm: Double,
    val heightMeters: Double,
    val hCamMeters: Double,
    val lStepMeters: Double
) {
    val hCamCm: Double get() = hCamMeters * 100.0
    val lStepCm: Double get() = lStepMeters * 100.0
}

/**
 * Toán học tính thông số người dùng từ chiều cao `H_user` (tách thuần Kotlin để Unit Test trên JVM).
 */
object UserProfileMath {

    const val H_CAM_RATIO: Double = 0.74
    const val L_STEP_RATIO: Double = 0.415

    const val MIN_HEIGHT_CM: Double = 100.0
    const val MAX_HEIGHT_CM: Double = 230.0
    const val DEFAULT_HEIGHT_CM: Double = 169.0

    /** Tính [UserBodyProfile] từ chiều cao theo cm (kẹp an toàn trong `[100, 230]` cm). */
    fun fromHeightCm(rawHeightCm: Double): UserBodyProfile {
        require(!rawHeightCm.isNaN() && !rawHeightCm.isInfinite()) { "Chiều cao không hợp lệ" }
        val safeCm = rawHeightCm.coerceIn(MIN_HEIGHT_CM, MAX_HEIGHT_CM)
        val heightM = round4(safeCm / 100.0)
        return UserBodyProfile(
            heightCm = round1(safeCm),
            heightMeters = heightM,
            hCamMeters = round4(H_CAM_RATIO * heightM),
            lStepMeters = round4(L_STEP_RATIO * heightM)
        )
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    private fun round4(v: Double): Double = (v * 10_000.0).roundToInt() / 10_000.0
}
