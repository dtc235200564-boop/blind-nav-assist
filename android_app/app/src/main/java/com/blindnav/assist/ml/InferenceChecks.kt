package com.blindnav.assist.ml

import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import vn.blindnav.core.CalibrationConfig
import vn.blindnav.core.CameraGeometry
import vn.blindnav.core.Environment

internal fun requireFloat32(input: DataType, output: DataType) {
    require(input == DataType.FLOAT32 && output == DataType.FLOAT32) {
        "LiteRT cần FLOAT32, nhận input=$input, output=$output"
    }
}

internal fun Interpreter.checkTensorTypes() =
    requireFloat32(getInputTensor(0).dataType(), getOutputTensor(0).dataType())

internal fun needsImageNet(name: String): Boolean {
    val key = name.lowercase()
    return ("depth_anything" in key || "dav2" in key) && "raw01" !in key && "builtin_norm" !in key
}

internal fun <T> checkpoint(env: Environment, indoor: T?, outdoor: T?): T? =
    if (env == Environment.INDOOR) indoor else outdoor

internal fun validDepth(values: FloatArray, width: Int, height: Int, calibration: CalibrationConfig,
                        environment: Environment, pitch: Double): Boolean {
    if (values.isEmpty() || values.size != width * height) return false
    if (values.count { it.isFinite() && it > 0f } * 4 < values.size) return false
    // Mirror TV4's default sample grid and lateral bounds, including affine correction.
    val affine = calibration.affineFor(environment)
    for (y in 1 until height step 2) {
        for (x in 1 until width step 2) {
            val raw = values[y * width + x]
            if (!raw.isFinite() || raw <= 0f) continue
            val z = affine.apply(raw.toDouble())
            if (z <= 0.05) continue
            val point = CameraGeometry.pointFromDepth(
                (x + 0.5) / width, (y + 0.5) / height, z, calibration.intrinsics, pitch
            )
            if (point.forward > 0 && kotlin.math.abs(point.lateral) <= 1.2) return true
        }
    }
    return false
}
