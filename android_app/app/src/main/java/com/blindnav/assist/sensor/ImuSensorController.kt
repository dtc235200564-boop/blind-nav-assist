package com.blindnav.assist.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.blindnav.assist.time.AndroidMonotonicClock
import com.blindnav.assist.time.MonotonicClock

/** Nguồn cảm biến IMU đang hoạt động trên thiết bị. */
enum class ImuSensorSource(val label: String) {
    NONE("CHƯA BẬT / KHÔNG CÓ CẢM BIẾN"),
    ROTATION_VECTOR("TYPE_ROTATION_VECTOR (Ưu tiên)"),
    GRAVITY("TYPE_GRAVITY (Dự phòng 1)"),
    ACCELEROMETER("TYPE_ACCELEROMETER (Dự phòng 2)")
}

/** Bản ghi IMU đầy đủ (gồm giá trị thô, giá trị sau Gait LPF và mốc `elapsedRealtimeNanos`). */
data class ImuTelemetry(
    val active: Boolean = false,
    val source: ImuSensorSource = ImuSensorSource.NONE,
    val rawPitchDeg: Double = 0.0,
    val rawRollDeg: Double = 0.0,
    val filteredPitchDeg: Double = 0.0,
    val filteredRollDeg: Double = 0.0,
    val yawDeg: Double = 0.0,
    val withinMountTarget: Boolean = false,
    val gaitLpfCutoffHz: Double = GaitLowPassFilter.DEFAULT_CUTOFF_HZ,
    val gaitLpfDelayMs: Double = 0.0,
    val sampleCount: Long = 0L,
    val lastTimestampNs: Long = 0L
) {
    val lastSampleNs get() = lastTimestampNs
    val hasSample get() = active && sampleCount > 0
    fun isStale(nowNs: Long) = !hasSample || nowNs - lastSampleNs > 1_000_000_000L
}

/**
 * Bộ đọc cảm biến IMU (`SensorManager`) + lọc dao động nhịp bước [GaitLowPassFilter] (TV3 - Ngày 4 / Thứ 5).
 *
 * Chiến lược chọn cảm biến tự động:
 * 1. `TYPE_ROTATION_VECTOR` (ít nhiễu gia tốc tuyến tính nhất).
 * 2. Fallback `TYPE_GRAVITY` nếu máy thiếu cảm biến tổng hợp rotation vector.
 * 3. Fallback `TYPE_ACCELEROMETER` nếu chỉ có gia tốc kế cơ bản.
 *
 * Mọi mẫu đọc đều gắn mốc `SystemClock.elapsedRealtimeNanos()` và đổ vào `FramePacket.imu`.
 */
class ImuSensorController(
    context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock(),
    private val gaitFilter: GaitLowPassFilter = GaitLowPassFilter(GaitLowPassFilter.DEFAULT_CUTOFF_HZ),
    private val onImuUpdated: (ImuTelemetry) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    @Volatile
    private var lastYawDeg: Double = 0.0

    @Volatile
    private var activeSource: ImuSensorSource = ImuSensorSource.NONE

    @Volatile
    private var isStarted: Boolean = false

    @Volatile
    private var sampleCounter: Long = 0L

    fun start(): Boolean {
        if (isStarted) return true
        val manager = sensorManager
        if (manager == null) {
            Log.e(TAG, "Không truy cập được SensorManager")
            return false
        }

        val (sensor, source) = selectBestSensor(manager)
        if (sensor == null) {
            Log.e(TAG, "Thiết bị không có cảm biến IMU (RotationVector / Gravity / Accelerometer)")
            onImuUpdated(ImuTelemetry(active = false, source = ImuSensorSource.NONE))
            return false
        }

        gaitFilter.reset()
        sampleCounter = 0L
        activeSource = source
        val registered = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        isStarted = registered

        Log.d(
            TAG,
            "[IMU] Started=$registered | source=${source.label} | gaitLPF=${gaitFilter.cutoffHz}Hz (delay~${"%.1f".format(gaitFilter.nominalDelayMs)}ms)"
        )
        onImuUpdated(
            ImuTelemetry(
                active = registered,
                source = source,
                gaitLpfCutoffHz = gaitFilter.cutoffHz,
                gaitLpfDelayMs = gaitFilter.nominalDelayMs
            )
        )
        return registered
    }

    fun stop() {
        if (!isStarted) return
        sensorManager?.unregisterListener(this)
        isStarted = false
        activeSource = ImuSensorSource.NONE
        onImuUpdated(ImuTelemetry(active = false, source = ImuSensorSource.NONE))
        Log.d(TAG, "[IMU] Stopped")
    }

    override fun onSensorChanged(event: SensorEvent) {
        val rawOrientation = when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                SensorManager.getOrientation(rotationMatrix, orientationAngles)
                lastYawDeg = Math.toDegrees(orientationAngles[0].toDouble())
                ChestOrientationMath.fromRotationMatrix3x3(rotationMatrix)
            }

            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                ChestOrientationMath.fromUpVector(
                    ux = event.values[0].toDouble(),
                    uy = event.values[1].toDouble(),
                    uz = event.values[2].toDouble()
                )
            }

            else -> return
        }

        // Dùng đồng hồ đơn điệu dùng chung của pipeline (SystemClock.elapsedRealtimeNanos()).
        val timestampNs = event.timestamp.takeIf { it > 0 } ?: clock.elapsedRealtimeNanos()
        val filtered = gaitFilter.filter(rawOrientation, timestampNs)
        val count = ++sampleCounter

        onImuUpdated(
            ImuTelemetry(
                active = true,
                source = activeSource,
                rawPitchDeg = rawOrientation.pitchDeg,
                rawRollDeg = rawOrientation.rollDeg,
                filteredPitchDeg = filtered.pitchDeg,
                filteredRollDeg = filtered.rollDeg,
                yawDeg = lastYawDeg,
                withinMountTarget = filtered.isWithinMountTarget,
                gaitLpfCutoffHz = gaitFilter.cutoffHz,
                gaitLpfDelayMs = gaitFilter.nominalDelayMs,
                sampleCount = count,
                lastTimestampNs = timestampNs
            )
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Không cần xử lý ở Ngày 4.
    }

    private fun selectBestSensor(manager: SensorManager): Pair<Sensor?, ImuSensorSource> {
        manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            return it to ImuSensorSource.ROTATION_VECTOR
        }
        manager.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let {
            return it to ImuSensorSource.GRAVITY
        }
        manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            return it to ImuSensorSource.ACCELEROMETER
        }
        return null to ImuSensorSource.NONE
    }

    companion object {
        private const val TAG = "BlindNavImu"
    }
}
