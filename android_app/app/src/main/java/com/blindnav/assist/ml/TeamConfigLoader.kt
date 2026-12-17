package com.blindnav.assist.ml

import android.content.Context
import android.util.Log
import com.blindnav.assist.benchmark.LiteRtNpuSpikeRunner
import vn.blindnav.core.CalibrationConfig
import vn.blindnav.core.ClassInfo
import vn.blindnav.core.ClassRegistry
import java.io.File

/** Kết quả nạp cấu hình chuẩn của nhóm (TV1 `classes.yaml` & TV2 `device_calibration.json`). */
data class LoadedTeamConfigs(
    val classRegistry: ClassRegistry,
    val calibration: CalibrationConfig,
    val classesSource: String,
    val calibrationSource: String
)

/**
 * Nạp Single Source of Truth từ TV1 (`ai_pipeline/classes.yaml`) và TV2 (`device_calibration.json`):
 * - Ưu tiên bản ghi đè đặt tại `/sdcard/Android/data/com.blindnav.assist/files/models/` (cho phép
 *   cập nhật thông số hiệu chuẩn Ace 3V thật bằng `adb push` mà không cần build lại APK).
 * - Nếu không có bản ghi đè ngoài, đọc trực tiếp từ `assets/config/` đã đồng bộ tự động lúc build Gradle.
 */
object TeamConfigLoader {

    private const val TAG = "BlindNavConfigLoader"
    private const val ASSET_CLASSES = "config/classes.yaml"
    private const val ASSET_CALIBRATION = "config/device_calibration.json"

    fun load(context: Context): LoadedTeamConfigs {
        val extDir = File(context.getExternalFilesDir(null), LiteRtNpuSpikeRunner.MODELS_DIR_NAME)

        val (registry, classesSource) = loadClasses(context, File(extDir, "classes.yaml"))
        val (calibration, calibSource) = loadCalibration(context, File(extDir, "device_calibration.json"))

        Log.d(TAG, "Loaded classes(${registry.size}) from [$classesSource]; calib(${calibration.depthSource}) from [$calibSource]")
        return LoadedTeamConfigs(
            classRegistry = registry,
            calibration = calibration,
            classesSource = classesSource,
            calibrationSource = calibSource
        )
    }

    private fun loadClasses(context: Context, externalFile: File): Pair<ClassRegistry, String> {
        if (externalFile.isFile) {
            try {
                return ClassRegistry.fromYaml(externalFile.readText()) to "external:${externalFile.name}"
            } catch (ex: Exception) {
                Log.w(TAG, "Lỗi đọc external classes.yaml, fallback về assets: ${ex.message}")
            }
        }
        return try {
            val yaml = context.assets.open(ASSET_CLASSES).bufferedReader().use { it.readText() }
            ClassRegistry.fromYaml(yaml) to "assets:$ASSET_CLASSES"
        } catch (ex: Exception) {
            Log.w(TAG, "Không đọc được assets/$ASSET_CLASSES, dùng fallback VN-12 nội bộ: ${ex.message}")
            defaultVn12Registry() to "builtin:vn12_fallback"
        }
    }

    private fun loadCalibration(context: Context, externalFile: File): Pair<CalibrationConfig, String> {
        if (externalFile.isFile) {
            try {
                return CalibrationConfig.fromJson(externalFile.readText()) to "external:${externalFile.name}"
            } catch (ex: Exception) {
                Log.w(TAG, "Lỗi đọc external device_calibration.json, fallback về assets: ${ex.message}")
            }
        }
        return try {
            val json = context.assets.open(ASSET_CALIBRATION).bufferedReader().use { it.readText() }
            CalibrationConfig.fromJson(json) to "assets:$ASSET_CALIBRATION"
        } catch (ex: Exception) {
            Log.w(TAG, "Không đọc được assets/$ASSET_CALIBRATION, dùng CalibrationConfig.SAMPLE: ${ex.message}")
            CalibrationConfig.SAMPLE to "builtin:CalibrationConfig.SAMPLE"
        }
    }

    fun defaultVn12Registry(): ClassRegistry = ClassRegistry(
        listOf(
            ClassInfo(0, "person", "Người", 1, 1.0, "STOP", true, false),
            ClassInfo(1, "motorbike", "Xe máy", 1, 1.5, "STOP", true, false),
            ClassInfo(2, "car", "Ô tô", 1, 1.6, "STOP", true, false),
            ClassInfo(3, "electric_pole", "Cột điện", 2, 1.2, "STOP", true, false),
            ClassInfo(4, "construction_barrier", "Rào chắn", 2, 1.2, "STOP", true, false),
            ClassInfo(5, "pothole", "Ổ gà", 3, 1.4, "STOP", true, true),
            ClassInfo(6, "stairs_up", "Cầu thang lên", 2, 1.1, "STOP", true, false),
            ClassInfo(7, "stairs_down", "Cầu thang xuống", 3, 1.6, "STOP", true, true),
            ClassInfo(8, "curb", "Bậc thềm", 3, 1.1, "STOP", true, true),
            ClassInfo(9, "crosswalk", "Vạch qua đường", 2, 0.4, "NONE", true, false),
            ClassInfo(10, "chair", "Ghế", 1, 0.8, "STOP", true, false),
            ClassInfo(11, "table", "Bàn", 1, 0.8, "STOP", true, false)
        )
    )
}
