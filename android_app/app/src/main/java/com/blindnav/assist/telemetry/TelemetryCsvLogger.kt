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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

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

    private val telemetryDir = File(context.getExternalFilesDir(null), TELEMETRY_DIR_NAME)
    private val io = Executors.newSingleThreadExecutor { Thread(it, "TelemetryIO") }
    private var writer: BufferedWriter? = null
    private var currentFile: File? = null
    private val rowCount = AtomicLong()

    @Synchronized
    fun startSession(): File? {
        if (io.isShutdown) return null
        val file = File(telemetryDir, "telemetry_${System.currentTimeMillis()}.csv")
        currentFile = file
        io.execute {
            closeWriter()
            rowCount.set(0)
            try {
                telemetryDir.mkdirs()
                val output = BufferedWriter(FileWriter(file, false))
                writer = output
                output.write(TelemetryCsvFormatter.HEADER)
                output.newLine()
                output.flush()
            } catch (ex: Exception) {
                closeWriter()
                Log.e(TAG, "Không mở được CSV", ex)
            }
        }
        return file
    }

    @Synchronized
    fun logRow(row: TelemetryCsvRow) {
        if (io.isShutdown) return
        io.execute {
            val output = writer ?: return@execute
            try {
                output.write(TelemetryCsvFormatter.formatRow(row))
                output.newLine()
                if (rowCount.incrementAndGet() % FLUSH_EVERY_N_ROWS == 0L || row.alertLevel != "NONE") {
                    output.flush()
                }
            } catch (ex: Exception) {
                Log.w(TAG, "Lỗi ghi CSV", ex)
            }
        }
    }

    @Synchronized
    fun getCurrentFilePath(): String? = currentFile?.absolutePath

    fun getRowCount(): Long = rowCount.get()

    private fun closeWriter() {
        try {
            writer?.close()
        } catch (ex: Exception) {
            Log.w(TAG, "Lỗi đóng CSV", ex)
        } finally {
            writer = null
        }
    }

    @Synchronized
    fun close() {
        if (io.isShutdown) return
        io.execute { closeWriter() }
        io.shutdown()
    }

    companion object {
        private const val TAG = "BlindNavCsvLogger"
        const val TELEMETRY_DIR_NAME = "telemetry"
        private const val FLUSH_EVERY_N_ROWS = 10L
    }
}
