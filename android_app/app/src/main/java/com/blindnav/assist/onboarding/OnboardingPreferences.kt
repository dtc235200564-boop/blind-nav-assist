package com.blindnav.assist.onboarding

import android.content.Context

/**
 * Lưu trữ bền vững hồ sơ chiều cao `H_user` (`h_cam`, `L_step`) và trạng thái căn góc Onboarding
 * bằng `SharedPreferences` để người khiếm thị không phải thiết lập lại mỗi lần mở ứng dụng.
 */
class OnboardingPreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadBodyProfile(): UserBodyProfile {
        val heightCm = prefs.getFloat(KEY_HEIGHT_CM, UserProfileMath.DEFAULT_HEIGHT_CM.toFloat()).toDouble()
        return UserProfileMath.fromHeightCm(heightCm)
    }

    fun saveHeightCm(heightCm: Double): UserBodyProfile {
        val profile = UserProfileMath.fromHeightCm(heightCm)
        prefs.edit()
            .putFloat(KEY_HEIGHT_CM, profile.heightCm.toFloat())
            .apply()
        return profile
    }

    fun isAlignmentCompleted(): Boolean = prefs.getBoolean(KEY_ALIGNMENT_DONE, false)

    fun setAlignmentCompleted(done: Boolean) {
        prefs.edit().putBoolean(KEY_ALIGNMENT_DONE, done).apply()
    }

    companion object {
        private const val PREFS_NAME = "blindnav_onboarding_prefs"
        private const val KEY_HEIGHT_CM = "user_height_cm"
        private const val KEY_ALIGNMENT_DONE = "mount_alignment_completed"
    }
}
