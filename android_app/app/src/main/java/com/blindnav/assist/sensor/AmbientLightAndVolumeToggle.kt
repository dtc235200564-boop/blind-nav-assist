package com.blindnav.assist.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import vn.blindnav.core.Environment

/**
 * Cảm biến ánh sáng `TYPE_LIGHT` CHỈ nhắc nhẹ người dùng cân nhắc đổi chế độ `INDOOR ↔ OUTDOOR`,
 * tuyệt đối KHÔNG tự chuyển chế độ (tránh chuyển sai tại cửa kính / sảnh ra vào).
 */
class AmbientLightHintController(
    context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val currentEnvironmentProvider: () -> Environment,
    private val onHintSuggested: (suggestedEnv: Environment, lux: Float, hintMessage: String) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var lastHintNs: Long = -1L
    private var started: Boolean = false

    fun start() {
        if (started) return
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        started = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stop() {
        if (!started) return
        sensorManager?.unregisterListener(this)
        started = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_LIGHT) return
        val lux = event.values[0]
        val nowNs = clock.elapsedRealtimeNanos()
        if (lastHintNs >= 0L && (nowNs - lastHintNs) < HINT_COOLDOWN_NS) return

        val env = currentEnvironmentProvider()
        if (env == Environment.INDOOR && lux >= OUTDOOR_LUX_THRESHOLD) {
            lastHintNs = nowNs
            onHintSuggested(
                Environment.OUTDOOR,
                lux,
                "Ánh sáng mạnh ngoài trời. Giữ phím giảm âm lượng một giây nếu bạn đã ra ngoài trời."
            )
        } else if (env == Environment.OUTDOOR && lux <= INDOOR_LUX_THRESHOLD) {
            lastHintNs = nowNs
            onHintSuggested(
                Environment.INDOOR,
                lux,
                "Ánh sáng yếu trong nhà. Giữ phím giảm âm lượng một giây nếu bạn đã vào trong nhà."
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val OUTDOOR_LUX_THRESHOLD = 3500f
        private const val INDOOR_LUX_THRESHOLD = 180f
        private const val HINT_COOLDOWN_NS = 45_000_000_000L // Nhắc tối đa 1 lần mỗi 45 giây
    }
}

/**
 * Bộ xử lý giữ phím giảm âm lượng (`KEYCODE_VOLUME_DOWN`) đúng **1.0 giây** để chuyển đổi
 * `INDOOR ↔ OUTDOOR` cho người khiếm thị (TV3 - Final Sprint).
 * Tách logic thời gian thuần Kotlin để Unit Test trên JVM.
 */
class VolumeKeyModeToggle(
    private val holdDurationMs: Long = DEFAULT_HOLD_MS
) {
    private var downStartMs: Long = -1L
    private var triggeredForCurrentPress: Boolean = false

    /** Gọi khi nhận `ACTION_DOWN` của phím giảm âm lượng; trả `true` đúng 1 lần khi giữ đủ [holdDurationMs]. */
    fun onVolumeDownPressed(eventTimeMs: Long): Boolean {
        if (downStartMs < 0L) {
            downStartMs = eventTimeMs
            triggeredForCurrentPress = false
            return false
        }
        if (!triggeredForCurrentPress && (eventTimeMs - downStartMs) >= holdDurationMs) {
            triggeredForCurrentPress = true
            return true
        }
        return false
    }

    /** Gọi khi nhận `ACTION_UP` của phím giảm âm lượng. */
    fun onVolumeDownReleased() {
        downStartMs = -1L
        triggeredForCurrentPress = false
    }

    companion object {
        const val DEFAULT_HOLD_MS: Long = 1000L
    }
}
