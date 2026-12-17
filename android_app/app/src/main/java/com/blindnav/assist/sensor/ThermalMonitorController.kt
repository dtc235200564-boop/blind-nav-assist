package com.blindnav.assist.sensor

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import vn.blindnav.core.Mode

/** Trạng thái nhiệt và pin của thiết bị (đồng bộ với `contracts/frame_packet.schema.json` và CSV Telemetry). */
data class ThermalTelemetry(
    val thermalStatusName: String = "NONE",
    val mappedCoreMode: Mode = Mode.NORMAL,
    val batteryTempC: Float = 0.0f
)

/**
 * Ánh xạ thuần Kotlin từ `PowerManager.THERMAL_STATUS_*` sang chuỗi schema & `vn.blindnav.core.Mode`.
 */
object ThermalModeMapper {
    fun mapAndroidThermalStatus(status: Int): Pair<String, Mode> = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "NONE" to Mode.NORMAL
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT" to Mode.NORMAL
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE" to Mode.MODERATE
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE" to Mode.SEVERE
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL" to Mode.SEVERE
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY" to Mode.SEVERE
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN" to Mode.SEVERE
        else -> "NONE" to Mode.NORMAL
    }
}

/**
 * Giám sát trạng thái nhiệt Android (`PowerManager.OnThermalStatusChangedListener`, API 29+)
 * và đọc nhiệt độ pin (`BatteryManager.EXTRA_TEMPERATURE`) phục vụ hạ tải FPS tự động và log CSV 45 phút.
 */
class ThermalMonitorController(
    context: Context,
    private val onThermalChanged: (ThermalTelemetry) -> Unit
) {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    @Volatile
    private var currentTelemetry: ThermalTelemetry = ThermalTelemetry()

    fun getCurrent(): ThermalTelemetry = currentTelemetry.copy(batteryTempC = readBatteryTempC())

    fun start() {
        val tempC = readBatteryTempC()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            val (name, mode) = ThermalModeMapper.mapAndroidThermalStatus(powerManager.currentThermalStatus)
            currentTelemetry = ThermalTelemetry(name, mode, tempC)
            onThermalChanged(currentTelemetry)

            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                val (newName, newMode) = ThermalModeMapper.mapAndroidThermalStatus(status)
                val newTemp = readBatteryTempC()
                currentTelemetry = ThermalTelemetry(newName, newMode, newTemp)
                Log.d(TAG, "[THERMAL] status=$newName -> Mode=$newMode | battery=${"%.1f".format(newTemp)}°C")
                onThermalChanged(currentTelemetry)
            }
            thermalListener = listener
            powerManager.addThermalStatusListener(listener)
        } else {
            currentTelemetry = ThermalTelemetry("NONE", Mode.NORMAL, tempC)
            onThermalChanged(currentTelemetry)
        }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListener != null) {
            try {
                powerManager?.removeThermalStatusListener(thermalListener!!)
            } catch (_: Throwable) {
            }
            thermalListener = null
        }
    }

    /** Đọc nhiệt độ pin (°C) trực tiếp từ sticky broadcast `ACTION_BATTERY_CHANGED`. */
    fun readBatteryTempC(): Float {
        return try {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenthsC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            tenthsC / 10.0f
        } catch (_: Throwable) {
            0.0f
        }
    }

    companion object {
        private const val TAG = "BlindNavThermal"
    }
}
