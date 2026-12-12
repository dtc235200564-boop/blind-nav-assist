package vn.blindnav.core

import kotlin.math.PI

/**
 * Bộ lọc thông thấp 2 tầng cho nhịp bước chân (Gait LPF, tài liệu Pipeline Bước 3).
 *
 * Khi đi bộ, điện thoại đeo ngực nhún lên xuống theo bước (~1.6–2 bước/giây) làm khoảng cách đo được dao động.
 * Bộ lọc giữ lại thay đổi CHẬM (vật lại gần thật) và giảm dao động NHANH (nhịp bước), tần số cắt mặc định 1.5 Hz.
 * Chạy được với khoảng cách giữa các mẫu không đều (Depth 2–8 FPS).
 *
 * Cái giá: kết quả TRỄ khoảng [delaySeconds] (~0.21 s ở 1.5 Hz). Độ trễ này phải cộng vào ngân sách trễ,
 * và [Kalman2D] tự bù lại bằng cách ngoại suy khoảng cách về hiện tại.
 */
class GaitLowPass(cutoffHz: Double = 1.5) {
    init {
        require(cutoffHz > 0) { "cutoffHz phải > 0" }
    }

    private val tau = 1.0 / (2 * PI * cutoffHz)
    private var s1: Double? = null
    private var s2 = 0.0

    /** Độ trễ xấp xỉ của bộ lọc (giây) với tín hiệu thay đổi chậm. */
    val delaySeconds: Double = 2 * tau

    /** Đưa vào một mẫu [x] cách mẫu trước [dtSec] giây, nhận về giá trị đã lọc. */
    fun filter(x: Double, dtSec: Double): Double {
        val prev = s1
        if (prev == null) {
            s1 = x; s2 = x
            return x
        }
        val a = dtSec / (tau + dtSec)
        val next = prev + a * (x - prev)
        s1 = next
        s2 += a * (next - s2)
        return s2
    }

    fun reset() {
        s1 = null
    }
}

/**
 * Kalman 1 chiều mô hình "vận tốc không đổi": trạng thái [x, v] (vị trí, vận tốc).
 * [accelStd]: vật có thể đổi tốc độ nhanh cỡ nào (càng lớn càng bám nhanh nhưng càng nhiễu).
 * [measStd]: độ nhiễu của phép đo.
 */
internal class ConstantVelocityKalman(private val accelStd: Double, private val measStd: Double) {
    var x = 0.0
        private set
    var v = 0.0
        private set
    var initialized = false
        private set

    // Ma trận hiệp phương sai P = [[p00, p01], [p01, p11]]
    private var p00 = 0.0
    private var p01 = 0.0
    private var p11 = 0.0

    fun predict(dt: Double) {
        if (!initialized || dt <= 0) return
        x += v * dt
        val q = accelStd * accelStd
        val dt2 = dt * dt
        val n00 = p00 + 2 * dt * p01 + dt2 * p11 + q * dt2 * dt2 / 4
        val n01 = p01 + dt * p11 + q * dt2 * dt / 2
        val n11 = p11 + q * dt2
        p00 = n00; p01 = n01; p11 = n11
    }

    fun update(z: Double) {
        if (!initialized) {
            x = z; v = 0.0
            p00 = measStd * measStd; p01 = 0.0; p11 = 4.0
            initialized = true
            return
        }
        val s = p00 + measStd * measStd
        val k0 = p00 / s
        val k1 = p01 / s
        val y = z - x
        x += k0 * y
        v += k1 * y
        val n00 = (1 - k0) * p00
        val n01 = (1 - k0) * p01
        val n11 = p11 - k1 * p01
        p00 = n00; p01 = n01; p11 = n11
    }
}

/** Thông số Kalman2D. Giá trị khởi điểm, chỉnh lại khi phát lại clip thực địa. */
data class Kalman2DConfig(
    val uAccelStd: Double = 0.5, // u chuẩn hóa 0..1 / s²
    val uMeasStd: Double = 0.02, // nhiễu vị trí khung YOLO (2% bề ngang ảnh)
    val dAccelStd: Double = 1.5, // m/s²
    val dMeasStd: Double = 0.15, // m, nhiễu khoảng cách sau hiệu chuẩn
    val gaitCutoffHz: Double = 1.5,
    val minClosingSpeed: Double = 0.15, // m/s: lại gần chậm hơn mức này coi như không lại gần (không tính TTC)
)

/**
 * Theo dõi MỘT vật cản (một track_id) với trạng thái [u, u_dot, d, d_dot]:
 *  - u: vị trí ngang trong ảnh (0 = mép trái, 1 = mép phải), u_dot: tốc độ dịch ngang
 *  - d: khoảng cách ngang trên mặt đất (m), d_dot: tốc độ thay đổi (âm = đang lại gần)
 *
 * YOLO cho u ở mỗi khung (15–20 FPS); Depth cho d thưa hơn (5–8 FPS). Giữa hai lần có Depth, bộ lọc dự đoán d.
 * Khoảng cách đi qua [GaitLowPass] trước khi vào Kalman; độ trễ của bộ lọc được bù khi đọc [d].
 */
class Kalman2D(private val config: Kalman2DConfig = Kalman2DConfig()) {
    private val kfU = ConstantVelocityKalman(config.uAccelStd, config.uMeasStd)
    private val kfD = ConstantVelocityKalman(config.dAccelStd, config.dMeasStd)
    private val gait = GaitLowPass(config.gaitCutoffHz)
    private var lastNs: Long? = null
    private var lastDepthNs: Long? = null

    val u: Double get() = kfU.x
    val uDot: Double get() = kfU.v
    val dDot: Double get() = kfD.v

    /** Khoảng cách hiện tại (m), đã bù độ trễ của bộ lọc bước chân. */
    val d: Double get() = maxOf(0.0, kfD.x + kfD.v * gait.delaySeconds)

    val hasDistance: Boolean get() = kfD.initialized

    /** Độ trễ do bộ lọc bước chân gây ra (giây), để cộng vào ngân sách trễ. */
    val filterDelaySeconds: Double get() = gait.delaySeconds

    /**
     * Cập nhật tại thời điểm [tNs]. [u] từ YOLO (null nếu khung này không có), [dRaw] từ Depth (null nếu không có).
     */
    fun step(tNs: Long, u: Double? = null, dRaw: Double? = null) {
        val prev = lastNs
        if (prev != null && tNs > prev) {
            val dt = (tNs - prev) / 1e9
            kfU.predict(dt)
            kfD.predict(dt)
        }
        if (prev == null || tNs > prev) lastNs = tNs

        if (u != null) kfU.update(u)
        if (dRaw != null) {
            val lastD = lastDepthNs
            val dtDepth = if (lastD == null) 0.0 else (tNs - lastD) / 1e9
            kfD.update(gait.filter(dRaw, dtDepth))
            lastDepthNs = tNs
        }
    }

    /** Time-To-Collision (giây): còn bao lâu nữa chạm vật. null nếu vật không lại gần. */
    fun ttc(): Double? {
        if (!kfD.initialized) return null
        val closing = -kfD.v
        return if (closing > config.minClosingSpeed) d / closing else null
    }
}

/** Kết quả đánh giá va chạm cho một vật. */
enum class CollisionLevel {
    NONE,
    TTC_WARNING, // sắp va chạm (TTC ≤ 2.5 s), đã xác nhận đủ N khung
    PROXIMITY_CRITICAL, // đã ở rất gần (≤ 1.2 m) -> báo ngay, không chờ
}

/**
 * Hai đường cảnh báo (tài liệu Pipeline Bước 3):
 *  - Proximity: d ≤ 1.2 m -> CRITICAL NGAY, không chờ xác nhận (dùng khoảng cách thô mới nhất, không qua bộ lọc).
 *  - TTC: TTC ≤ 2.5 s VÀ vật ở trong hành lang đi -> chỉ báo khi đúng N = 3 khung LIÊN TIẾP, để tránh báo giả.
 * Mỗi vật (track_id) dùng một CollisionAssessor riêng.
 */
class CollisionAssessor(
    private val proximityM: Double = 1.2,
    private val ttcMaxSec: Double = 2.5,
    private val confirmFrames: Int = 3,
) {
    init {
        require(confirmFrames >= 1) { "confirmFrames phải >= 1" }
    }

    private var streak = 0

    /** Số khung liên tiếp đang thỏa điều kiện TTC. */
    val ttcStreak: Int get() = streak

    fun assess(dRaw: Double?, ttc: Double?, inCorridor: Boolean = true): CollisionLevel {
        val ttcHit = inCorridor && ttc != null && ttc <= ttcMaxSec
        streak = if (ttcHit) streak + 1 else 0
        return when {
            dRaw != null && dRaw <= proximityM -> CollisionLevel.PROXIMITY_CRITICAL
            streak >= confirmFrames -> CollisionLevel.TTC_WARNING
            else -> CollisionLevel.NONE
        }
    }

    fun reset() {
        streak = 0
    }
}
