package vn.blindnav.core

/**
 * @param minGapMs           hai cảnh báo cách nhau ít nhất bấy nhiêu (clip ≤ 300 ms + khoảng nghỉ để nghe đường)
 * @param highCooldownMs     cùng một mối nguy mức HIGH không nhắc lại trong khoảng này
 * @param criticalCooldownMs cùng một mối nguy mức CRITICAL nhắc lại sau khoảng này nếu vẫn còn
 */
data class SchedulerConfig(
    val minGapMs: Long = 700,
    val highCooldownMs: Long = 3_000,
    val criticalCooldownMs: Long = 1_500,
)

/** Cảnh báo được chọn phát. [interruptsCurrent] = true: TV3 phải NGẮT clip / rung đang phát để phát cái này. */
data class ScheduledAlert(val alert: HazardAlert, val interruptsCurrent: Boolean)

/**
 * Lịch phát cảnh báo: mỗi lần chỉ phát MỘT mối nguy (nguy hiểm nhất), tránh dồn dập làm người dùng rối.
 *  - Cooldown theo từng mối nguy; mối nguy nâng mức (HIGH -> CRITICAL) được báo ngay, bỏ qua cooldown.
 *  - Preemption: cảnh báo mức cao hơn được ngắt cảnh báo mức thấp vừa phát (kể cả trong minGap).
 *  - Cùng mối nguy nhưng gấp hơn (đã báo "Dừng!" vì TTC, rồi lọt vào vùng Proximity ≤ 1.2 m) được báo lại ngay.
 *  - FAIL_SAFE luôn được phát và ngắt mọi thứ (Watchdog đã tự chống lặp).
 */
class AlertScheduler(private val config: SchedulerConfig = SchedulerConfig()) {
    private class Last(val level: AlertLevel, val tNs: Long, val urgency: Int = 0)

    private var nextId = 1L
    private var lastAny: Last? = null
    private val lastByKey = HashMap<String, Last>()

    fun offer(candidates: List<HazardCandidate>, nowNs: Long): ScheduledAlert? {
        if (candidates.isEmpty()) return null
        val topRank = candidates.maxOf { it.level.rank }
        val last = lastAny
        for (c in candidates) {
            if (c.level.rank < topRank) break // còn mối nguy mức cao hơn (đang cooldown): không chen mức thấp vào
            val prevKey = lastByKey[c.key]
            if (prevKey != null) {
                val cooldown = if (c.level == AlertLevel.CRITICAL) config.criticalCooldownMs else config.highCooldownMs
                val escalated = c.level.rank > prevKey.level.rank ||
                    (c.level.rank == prevKey.level.rank && c.urgency > prevKey.urgency)
                if (!escalated && nowNs - prevKey.tNs < ms(cooldown)) continue
            }
            val sameHazardMoreUrgent = prevKey != null && c.level.rank == prevKey.level.rank && c.urgency > prevKey.urgency
            val preempts = last != null && (c.level.rank > last.level.rank || sameHazardMoreUrgent)
            if (last != null && nowNs - last.tNs < ms(config.minGapMs) && !preempts) return null
            return emit(c, nowNs, interrupts = preempts && nowNs - last!!.tNs < ms(config.minGapMs))
        }
        return null
    }

    fun failSafe(nowNs: Long, reason: String): ScheduledAlert {
        val alert = HazardAlert(
            alertId = nextId++, timestampNs = nowNs, frameId = null, level = AlertLevel.FAIL_SAFE,
            hazardType = HazardType.SYSTEM_FAULT, direction = Direction.NONE,
            // Checklist nghiệm thu: FAIL_SAFE = rung dài 400 ms + "Dừng!"
            audioClip = AudioClip.STOP, hapticPattern = HapticPattern.FAIL_SAFE, faultReason = reason,
        )
        lastAny = Last(AlertLevel.FAIL_SAFE, nowNs)
        return ScheduledAlert(alert, interruptsCurrent = true)
    }

    fun reset() {
        lastAny = null
        lastByKey.clear()
    }

    private fun emit(c: HazardCandidate, nowNs: Long, interrupts: Boolean): ScheduledAlert {
        val haptic = if (c.level == AlertLevel.CRITICAL) HapticPattern.CRITICAL else HapticPattern.HIGH
        val alert = HazardAlert(
            alertId = nextId++, timestampNs = nowNs, frameId = c.frameId, level = c.level, hazardType = c.type,
            direction = c.direction, audioClip = c.audio, hapticPattern = haptic,
            ttcS = c.ttcS, distanceM = c.distanceM, sourceTrackId = c.trackId,
        )
        val rec = Last(c.level, nowNs, c.urgency)
        lastAny = rec
        lastByKey[c.key] = rec
        // Dọn các mối nguy cũ để bộ nhớ không phình khi chạy lâu (45 phút)
        if (lastByKey.size > 64) lastByKey.values.removeAll { nowNs - it.tNs > ms(30_000) }
        return ScheduledAlert(alert, interrupts)
    }

    private fun ms(v: Long) = v * 1_000_000L
}
