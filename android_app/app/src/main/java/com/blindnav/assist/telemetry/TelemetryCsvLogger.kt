package com.blindnav.assist.telemetry

import android.content.Context
import android.util.Log
import vn.blindnav.core.Environment
import vn.blindnav.core.HazardAlert
import vn.blindnav.core.Mode
import vn.blindnav.core.WatchdogState
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.Locale

/** Một dòng dữ liệu 15 cột đúng đặc tả CSV phục vụ TV4 đo bền 45 phút & độ trễ vật lý. */
data class TelemetryCsvRow(
    val timestampNs: Long,
    val frameId: Long,
    val mode: Mode,
    val environment: Environment,
    val yoloFps: Double,
    val depthFps: Double,
    val yoloMs: Double,
    val depthMs: Double,
    val batteryTempC: Float,
    val thermalStatus: String,
    val watchdogState: WatchdogState,
    val alertLevel: String = "NONE",
    val hazardType: String = "NONE",
    val direction: String = "NONE",
    val dHorizM: Double? = null
)

/**
 * Bộ định dạng thuần Kotlin cho 15 cột CSV (tách khỏi File I/O để Unit Test kiểm chứng 100%).
 */
object TelemetryCsvFormatter {
    const val HEADER: String =
        "timestamp_ns,frame_id,mode,environment,yolo_fps,depth_fps,yolo_ms,depth_ms," +
            "battery_temp_c,thermal_status,watchdog_state,alert_level,hazard_type,direction,d_horiz_m"

    fun formatRow(row: TelemetryCsvRow): String {
        val distStr = row.dHorizM?.let { String.format(Locale.US, "%.2f", it) } ?: ""
        return String.format(
            Locale.US,
            "%d,%d,%s,%s,%.1f,%.1f,%.1f,%.1f,%.1f,%s,%s,%s,%s,%s,%s",
            row.timestampNs,
            row.frameId,
            row.mode.name,
            row.environment.name,
            row.yoloFps,
            row.depthFps,
            row.yoloMs,
            row.depthMs,
            row.batteryTempC,
            row.thermalStatus,
            row.watchdogState.name,
            row.alertLevel,
            row.hazardType,
            row.direction,
            distStr
        )
    }

    fun fromAlert(
        timestampNs: Long,
        frameId: Long,
        mode: Mode,
        environment: Environment,
        yoloFps: Double,
        depthFps: Double,
        yoloMs: Double,
        depthMs: Double,
        batteryTempC: Float,
        thermalStatus: String,
        watchdogState: WatchdogState,
        alert: HazardAlert?
    ): TelemetryCsvRow {
        return TelemetryCsvRow(
            timestampNs = timestampNs,
            frameId = frameId,
            mode = mode,
            environment = environment,
            yoloFps = yoloFps,
            depthFps = depthFps,
            yoloMs = yoloMs,
            depthMs = depthMs,
            batteryTempC = batteryTempC,
            thermalStatus = thermalStatus,
            watchdogState = watchdogState,
            alertLevel = alert?.level?.name ?: "NONE",
            hazardType = alert?.hazardType?.name ?: "NONE",
            direction = alert?.direction?.name ?: "NONE",
            dHorizM = alert?.distanceM
        )
    }
}

/**
 * Ghi log CSV hiệu năng & cảnh báo vào thư mục `/sdcard/Android/data/com.blindnav.assist/files/telemetry/`
 * để TV4 dùng `adb pull` phân tích chạy bền 45 phút (≥ 10 FPS) và độ trễ vật lý (TV3 - Final Sprint).
 */
class TelemetryCsvLogger(context: Context) {

    private val telemetryDir: File = File(context.getExternalFilesDir(null), TELEMETRY_DIR_NAME).apply {
        if (!exists()) mkdirs()
    }

    private var writer: BufferedWriter? = null
    private var currentFile: File? = null
    private var rowCount: Long = 0L

    @Synchronized
    fun startSession(): File? {
        close()
        return try {
            val file = File(telemetryDir, "telemetry_${System.currentTimeMillis()}.csv")
            val bw = BufferedWriter(FileWriter(file, false))
            bw.write(TelemetryCsvFormatter.HEADER)
            bw.newLine()
            bw.flush()
            writer = bw
            currentFile = file
            rowCount = 0L
            Log.d(TAG, "[CSV] Started telemetry log: ${file.absolutePath}")
            file
        } catch (ex: Exception) {
            Log.e(TAG, "[CSV] Không thể mở file telemetry CSV", ex)
            null
        }
    }

    @Synchronized
    fun logRow(row: TelemetryCsvRow) {
        val bw = writer ?: return
        try {
            bw.write(TelemetryCsvFormatter.formatRow(row))
            bw.newLine()
            rowCount++
            if (rowCount % FLUSH_EVERY_N_ROWS == 0L || row.alertLevel != "NONE") {
                bw.flush()
            }
        } catch (ex: Exception) {
            Log.w(TAG, "[CSV] Lỗi ghi dòng telemetry: ${ex.message}")
        }
    }

    @Synchronized
    fun getCurrentFilePath(): String? = currentFile?.absolutePath

    @Synchronized
    fun getRowCount(): Long = rowCount

    @Synchronized
    fun close() {
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Throwable) {
        }
        writer = null
    }

    companion object {
        private const val TAG = "BlindNavCsvLogger"
        const val TELEMETRY_DIR_NAME = "telemetry"
        private const val FLUSH_EVERY_N_ROWS = 10L
    }
}
