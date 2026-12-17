package com.blindnav.assist.sensor

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Góc tư thế điện thoại khi đeo dọc (Portrait) trước ngực (TV3 - Ngày 4 / Thứ 5).
 *
 * Quy ước dấu khớp chuẩn tài liệu Pipeline & `contracts/frame_packet.schema.json`:
 * - `pitchDeg`: độ chúc xuống của camera sau so với mặt phẳng ngang (độ, trong `[-90, 90]`).
 *   - `0°` = điện thoại thẳng đứng hoàn toàn, camera nhìn ngang.
 *   - `+10°` = camera sau chúc xuống đất `10°` (vùng mục tiêu đeo ngực: **`10° ± 2°`**).
 *   - Giá trị âm = camera ngửa lên trời.
 * - `rollDeg`: độ nghiêng sang trái/phải quanh trục nhìn (độ, trong `[-180, 180]`, mục tiêu **`|roll| ≤ 5°`**).
 */
data class ChestOrientation(
    val pitchDeg: Double,
    val rollDeg: Double
) {
    /** Kiểm tra tư thế đã vào vùng mục tiêu đeo ngực (`pitch ∈ [8°, 12°]` và `|roll| ≤ 5°`). */
    val isWithinMountTarget: Boolean
        get() = pitchDeg in TARGET_PITCH_MIN_DEG..TARGET_PITCH_MAX_DEG &&
            kotlin.math.abs(rollDeg) <= TARGET_MAX_ABS_ROLL_DEG

    companion object {
        const val TARGET_PITCH_CENTER_DEG = 10.0
        const val TARGET_PITCH_TOLERANCE_DEG = 2.0
        const val TARGET_PITCH_MIN_DEG = TARGET_PITCH_CENTER_DEG - TARGET_PITCH_TOLERANCE_DEG
        const val TARGET_PITCH_MAX_DEG = TARGET_PITCH_CENTER_DEG + TARGET_PITCH_TOLERANCE_DEG
        const val TARGET_MAX_ABS_ROLL_DEG = 5.0
    }
}

/**
 * Toán học quy đổi vector trọng lực / ma trận xoay Android sang góc `(pitchDeg, rollDeg)` đeo dọc trước ngực.
 * Tách thành object Kotlin thuần để kiểm thử đơn vị (Unit Test) chính xác trên JVM.
 */
object ChestOrientationMath {

    private const val RAD_TO_DEG = 180.0 / PI

    /**
     * Tính `(pitchDeg, rollDeg)` từ vector đơn vị hướng LÊN (World +Z) biểu diễn trong hệ tọa độ thiết bị `(ux, uy, uz)`:
     * - Từ `SensorManager.getRotationMatrixFromVector(R, values)`: truyền `(R[6], R[7], R[8])`.
     * - Từ `TYPE_GRAVITY` hoặc `TYPE_ACCELEROMETER`: truyền trực tiếp `(ax, ay, az)` (phản lực trọng trường hướng lên).
     */
    fun fromUpVector(ux: Double, uy: Double, uz: Double): ChestOrientation {
        val norm = sqrt(ux * ux + uy * uy + uz * uz)
        if (norm < 1e-6) {
            return ChestOrientation(pitchDeg = 0.0, rollDeg = 0.0)
        }
        val nx = ux / norm
        val ny = uy / norm
        val nz = uz / norm

        // Khi đeo dọc trước ngực (màn hình hướng về người, camera sau nhìn về -Z):
        // Camera chúc xuống đất θ > 0 => trục +Z nghiêng lên trên => nz = +sin(θ) > 0.
        val horizNorm = sqrt(nx * nx + ny * ny)
        val pitchDeg = (atan2(nz, horizNorm) * RAD_TO_DEG).coerceIn(-90.0, 90.0)

        // Khi nghiêng phải (đầu trên máy nghiêng sang +X), vector LÊN nghiêng về -X => rollDeg > 0.
        val rollDeg = (atan2(-nx, ny) * RAD_TO_DEG).coerceIn(-180.0, 180.0)

        return ChestOrientation(pitchDeg = pitchDeg, rollDeg = rollDeg)
    }

    /** Tính trực tiếp từ ma trận xoay 3x3 (9 phần tử) của `SensorManager.getRotationMatrixFromVector`. */
    fun fromRotationMatrix3x3(rotationMatrix: FloatArray): ChestOrientation {
        require(rotationMatrix.size >= 9) { "Ma trận xoay phải có ít nhất 9 phần tử" }
        return fromUpVector(
            ux = rotationMatrix[6].toDouble(),
            uy = rotationMatrix[7].toDouble(),
            uz = rotationMatrix[8].toDouble()
        )
    }
}
