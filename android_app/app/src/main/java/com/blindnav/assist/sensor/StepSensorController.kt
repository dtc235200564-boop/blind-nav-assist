package com.blindnav.assist.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock
import kotlin.math.sqrt

/** Nguồn phát hiện bước chân hiện đang hoạt động. */
enum class StepDetectorSource(val label: String) {
    NONE("CHƯA BẬT"),
    HARDWARE_STEP_DETECTOR("TYPE_STEP_DETECTOR (Phần cứng)"),
    ACCELEROMETER_FALLBACK("TYPE_ACCELEROMETER (Fallback do thiếu/trễ >300ms)")
}

/** Thông số cảm biến bước chân phục vụ StepMemory của TV4 (`BlindNavCoreEngine.onStepDetected`). */
data class StepTelemetry(
    val active: Boolean = false,
    val source: StepDetectorSource = StepDetectorSource.NONE,
    val totalSteps: Long = 0L,
    val lastStepTimestampNs: Long = 0L,
    val measuredHwLatencyMs: Double = 0.0
)

/**
 * Bộ phát hiện đỉnh bước chân thuần Kotlin từ độ lớn gia tốc kế `|a|` (fallback khi máy không có
 * `TYPE_STEP_DETECTOR` hoặc cảm biến phần cứng có độ trễ > 300 ms).
 */
class AccelerometerStepFallback(
    private val peakThresholdG: Double = 1.18,
    private val minStepIntervalNs: Long = 350_000_000L // tối đa ~2.8 bước/giây
) {
    private var gravityFiltered = 9.81
    private var wasAbove = false
    private var lastStepNs = -1L

    fun onAcceleration(ax: Double, ay: Double, az: Double, timestampNs: Long): Boolean {
        val mag = sqrt(ax * ax + ay * ay + az * az)
        gravityFiltered = 0.9 * gravityFiltered + 0.1 * mag
        val ratioG = if (gravityFiltered > 1.0) mag / gravityFiltered else 1.0

        val isAbove = ratioG >= peakThresholdG
        val triggered = isAbove && !wasAbove &&
            (lastStepNs < 0L || (timestampNs - lastStepNs) >= minStepIntervalNs)
        wasAbove = isAbove
        if (triggered) {
            lastStepNs = timestampNs
        }
        return triggered
    }

    fun reset() {
        gravityFiltered = 9.81
        wasAbove = false
        lastStepNs = -1L
    }
}

/**
 * Bộ điều khiển đếm bước chân (TV3 - Final Sprint):
 * - Ưu tiên `Sensor.TYPE_STEP_DETECTOR` và đo độ trễ thực tế giữa `event.timestamp` và `elapsedRealtimeNanos()`.
 * - Nếu thiết bị thiếu `TYPE_STEP_DETECTOR`, thiếu quyền `ACTIVITY_RECOGNITION` hoặc đo thấy trễ liên tục
 *   `> 300 ms`, tự động chuyển sang [AccelerometerStepFallback] để không làm chậm `StepMemory`.
 */
class StepSensorController(
    context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val onStepDetected: (timestampNs: Long, telemetry: StepTelemetry) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelFallback = AccelerometerStepFallback()

    @Volatile
    private var source: StepDetectorSource = StepDetectorSource.NONE

    @Volatile
    private var totalSteps: Long = 0L

    @Volatile
    private var highLatencyCount: Int = 0

    @Volatile
    private var started: Boolean = false

    fun start(): Boolean {
        if (started) return true
        val manager = sensorManager ?: return false
        accelFallback.reset()
        highLatencyCount = 0

        val hwStep = manager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        if (hwStep != null) {
            val ok = try {
                manager.registerListener(this, hwStep, SensorManager.SENSOR_DELAY_FASTEST)
            } catch (ex: SecurityException) {
                Log.w(TAG, "Thiếu quyền ACTIVITY_RECOGNITION cho TYPE_STEP_DETECTOR -> fallback gia tốc kế: ${ex.message}")
                false
            }
            if (ok) {
                source = StepDetectorSource.HARDWARE_STEP_DETECTOR
                started = true
                Log.d(TAG, "[STEP] Started TYPE_STEP_DETECTOR (ngưỡng fallback trễ > ${MAX_HW_LATENCY_MS} ms)")
                return true
            }
        }

        return switchToAccelerometerFallback(manager, "Thiết bị thiếu hoặc không đăng ký được TYPE_STEP_DETECTOR")
    }

    private fun switchToAccelerometerFallback(manager: SensorManager, reason: String): Boolean {
        manager.unregisterListener(this)
        val accel = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        val ok = manager.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME)
        if (ok) {
            source = StepDetectorSource.ACCELEROMETER_FALLBACK
            started = true
            Log.w(TAG, "[STEP] Switched to ACCELEROMETER_FALLBACK: $reason")
        }
        return ok
    }

    fun stop() {
        if (!started) return
        sensorManager?.unregisterListener(this)
        started = false
        source = StepDetectorSource.NONE
    }

    override fun onSensorChanged(event: SensorEvent) {
        val nowNs = clock.elapsedRealtimeNanos()
        when (event.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                // Đo độ trễ phần cứng (chỉ có ý nghĩa khi event.timestamp cùng miền elapsedRealtimeNanos).
                val deltaMs = (nowNs - event.timestamp) / 1_000_000.0
                val measuredLatencyMs = if (deltaMs in 0.0..5_000.0) deltaMs else 0.0

                val count = ++totalSteps
                val telemetry = StepTelemetry(
                    active = true,
                    source = source,
                    totalSteps = count,
                    lastStepTimestampNs = nowNs,
                    measuredHwLatencyMs = measuredLatencyMs
                )
                onStepDetected(nowNs, telemetry)

                if (measuredLatencyMs > MAX_HW_LATENCY_MS) {
                    highLatencyCount++
                    if (highLatencyCount >= 3) {
                        sensorManager?.let {
                            switchToAccelerometerFallback(
                                it,
                                "TYPE_STEP_DETECTOR trễ ${"%.0f".format(measuredLatencyMs)}ms > ${MAX_HW_LATENCY_MS}ms"
                            )
                        }
                    }
                } else {
                    highLatencyCount = 0
                }
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val fired = accelFallback.onAcceleration(
                    event.values[0].toDouble(),
                    event.values[1].toDouble(),
                    event.values[2].toDouble(),
                    nowNs
                )
                if (fired) {
                    val count = ++totalSteps
                    val telemetry = StepTelemetry(
                        active = true,
                        source = source,
                        totalSteps = count,
                        lastStepTimestampNs = nowNs,
                        measuredHwLatencyMs = 0.0
                    )
                    onStepDetected(nowNs, telemetry)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val TAG = "BlindNavStep"
        const val MAX_HW_LATENCY_MS: Double = 300.0
    }
}
