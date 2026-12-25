package vn.blindnav.core

/**
 * Trạng thái của Watchdog (tài liệu Pipeline, Bước 4): NORMAL → DEGRADED → FAIL_SAFE → RECOVER.
 *
 *  NORMAL     mọi thứ ổn.
 *  DEGRADED   có dấu hiệu đáng ngờ nhẹ (ảnh xấu thoáng qua) – chưa báo, theo dõi tiếp.
 *  FAIL_SAFE  hệ thống KHÔNG đáng tin -> phát cảnh báo FAIL_SAFE (rung dài 400 ms + "Dừng!").
 *  RECOVER    lỗi vừa hết, đang chờ ổn định đủ T_RECOVER rồi mới về NORMAL.
 */
enum class WatchdogState { NORMAL, DEGRADED, FAIL_SAFE, RECOVER }

/** Loại lỗi Watchdog phát hiện. */
enum class Fault {
    STALL, // camera ngừng gửi khung > T_WD_STALL
    STALE_DETECTION, // YOLO không có kết quả mới > T_STALE
    STALE_DEPTH, // Depth không có kết quả mới > T_STALE
    QUALITY, // QualityGate đang báo ảnh xấu (tối / mờ / che lens / nghiêng)
}

/** Thông số thời gian (ms). Mặc định theo tài liệu Pipeline. T_STALE lấy từ [Mode]. */
data class WatchdogConfig(
    val tStallMs: Long = 500, // T_WD_STALL
    val tDebounceMs: Long = 1_000, // T_DEBOUNCE: ảnh xấu kéo dài bao lâu mới FAIL_SAFE; và khoảng cách tối thiểu giữa 2 lần phát
    val tRecoverMs: Long = 2_000, // T_RECOVER: phải ổn định bao lâu mới về NORMAL
    val tAlertMaxMs: Long = 1_500, // T_ALERT_MAX: đang FAIL_SAFE thì nhắc lại ít nhất mỗi 1.5 s (không để người dùng tưởng đã an toàn)
    val minStaleMs: Long = 0, // Sàn T_STALE tùy chọn (0 = dùng đúng Mode.tStaleMs theo spec)
)

/** Kết quả mỗi lần [ModeAwareWatchdog.tick]. */
data class WatchdogStatus(
    val state: WatchdogState,
    val faults: Set<Fault>,
    /** true = phải phát cảnh báo FAIL_SAFE NGAY BÂY GIỜ (đã chống lặp sẵn). */
    val emitFailSafe: Boolean,
) {
    /** Lý do cho trường `fault_reason` của HazardAlert: STALL > STALE > QUALITY_REJECT. */
    val faultReason: String?
        get() = when {
            Fault.STALL in faults -> "STALL"
            Fault.STALE_DETECTION in faults || Fault.STALE_DEPTH in faults -> "STALE"
            Fault.QUALITY in faults -> "QUALITY_REJECT"
            else -> null
        }
}

/**
 * "Chó canh gác" an toàn: phát hiện khi CHÍNH HỆ THỐNG không đáng tin và buộc phải báo, không được im lặng.
 *
 * Cách dùng (mọi thời điểm là SystemClock.elapsedRealtimeNanos()):
 * ```
 * val wd = ModeAwareWatchdog(startNs = now)
 * camera:   wd.onFrame(t)            mỗi khung camera
 * YOLO:     wd.onDetection(t)        mỗi kết quả nhận diện
 * Depth:    wd.onDepth(t)            mỗi kết quả độ sâu
 * Quality:  wd.onQuality(ok, t)      kết quả QualityGate mỗi khung
 * Nhiệt:    wd.setMode(Mode.MODERATE)
 * Định kỳ (vd. mỗi 50 ms): val s = wd.tick(now); if (s.emitFailSafe) phát FAIL_SAFE
 * ```
 * Hãy tạo Watchdog khi pipeline ĐÃ SẴN SÀNG (model đã nạp xong); trước đó chưa có dữ liệu nên nó sẽ báo lỗi – đúng ý đồ.
 *
 * Quy tắc:
 *  - STALL / STALE là lỗi "cứng" (đã chờ đủ timeout) -> FAIL_SAFE ngay.
 *    Trễ tối đa từ dữ liệu cuối đến cảnh báo = T_STALE (≤ 750 ms) < T_ALERT_MAX.
 *  - QUALITY là lỗi "mềm" (dễ chập chờn) -> DEGRADED trước, kéo dài ≥ T_DEBOUNCE mới FAIL_SAFE.
 *  - Hết lỗi -> RECOVER; sạch lỗi liên tục T_RECOVER -> NORMAL; có lỗi lại trong RECOVER -> FAIL_SAFE.
 */
class ModeAwareWatchdog(
    startNs: Long,
    mode: Mode = Mode.NORMAL,
    private val config: WatchdogConfig = WatchdogConfig(),
) {
    var mode: Mode = mode
        private set

    var state: WatchdogState = WatchdogState.NORMAL
        private set

    private var lastFrameNs = startNs
    private var lastDetectionNs = startNs
    private var lastDepthNs = startNs
    private var qualityBadSinceNs: Long? = null
    private var recoverSinceNs = 0L
    private var lastEmitNs: Long? = null

    /** Đổi chế độ khi trạng thái nhiệt thay đổi. Nhớ đổi cả Ring Buffer: buffer.resizeFor(mode). */
    @Synchronized
    fun setMode(newMode: Mode) {
        mode = newMode
    }

    @Synchronized
    fun onFrame(tNs: Long) {
        lastFrameNs = maxOf(lastFrameNs, tNs)
    }

    @Synchronized
    fun onDetection(tNs: Long) {
        lastDetectionNs = maxOf(lastDetectionNs, tNs)
    }

    @Synchronized
    fun onDepth(tNs: Long) {
        lastDepthNs = maxOf(lastDepthNs, tNs)
    }

    @Synchronized
    fun onQuality(passed: Boolean, tNs: Long) {
        if (passed) {
            qualityBadSinceNs = null
        } else if (qualityBadSinceNs == null) {
            qualityBadSinceNs = tNs
        }
    }

    /** Đánh giá lại tình trạng tại thời điểm [nowNs]. Gọi định kỳ. */
    @Synchronized
    fun tick(nowNs: Long): WatchdogStatus {
        val faults = currentFaults(nowNs)
        val hard = faults.any { it != Fault.QUALITY }
        val badSince = qualityBadSinceNs
        val qualityPersistent = badSince != null && nowNs - badSince >= ms(config.tDebounceMs)
        val failing = hard || qualityPersistent

        var emit = false
        when (state) {
            WatchdogState.NORMAL, WatchdogState.DEGRADED -> when {
                failing -> { state = WatchdogState.FAIL_SAFE; emit = canEmit(nowNs) }
                faults.isNotEmpty() -> state = WatchdogState.DEGRADED
                else -> state = WatchdogState.NORMAL
            }
            WatchdogState.FAIL_SAFE ->
                if (faults.isEmpty()) {
                    state = WatchdogState.RECOVER
                    recoverSinceNs = nowNs
                } else {
                    val last = lastEmitNs
                    emit = last == null || nowNs - last >= ms(config.tAlertMaxMs)
                }
            WatchdogState.RECOVER -> when {
                faults.isNotEmpty() -> { state = WatchdogState.FAIL_SAFE; emit = canEmit(nowNs) }
                nowNs - recoverSinceNs >= ms(config.tRecoverMs) -> state = WatchdogState.NORMAL
            }
        }
        if (emit) lastEmitNs = nowNs
        return WatchdogStatus(state, faults, emit)
    }

    private fun currentFaults(nowNs: Long): Set<Fault> {
        val stale = ms(maxOf(mode.tStaleMs, config.minStaleMs))
        return buildSet {
            if (nowNs - lastFrameNs > ms(config.tStallMs)) add(Fault.STALL)
            if (nowNs - lastDetectionNs > stale) add(Fault.STALE_DETECTION)
            if (nowNs - lastDepthNs > stale) add(Fault.STALE_DEPTH)
            if (qualityBadSinceNs != null) add(Fault.QUALITY)
        }
    }

    /** Chống lặp: hai lần phát FAIL_SAFE phải cách nhau ít nhất T_DEBOUNCE. */
    private fun canEmit(nowNs: Long): Boolean {
        val last = lastEmitNs ?: return true
        return nowNs - last >= ms(config.tDebounceMs)
    }

    private fun ms(v: Long) = v * 1_000_000L
}
