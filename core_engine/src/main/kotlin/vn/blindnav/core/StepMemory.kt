package vn.blindnav.core

import kotlin.math.abs

/**
 * @param edgeYNorm        vật được coi là "ra khỏi mép dưới" nếu lần cuối thấy y_max ≥ giá trị này
 * @param remindM          nhắc lại khi khoảng cách còn lại trong (0, remindM]
 * @param clearBelowM      xóa khi đã bước qua: còn lại < giá trị này (âm = đã đi quá vật)
 * @param maxYawChangeDeg  người dùng quay hướng quá góc này thì xóa (đã đổi đường)
 * @param maxIdleMs        không có bước chân nào trong khoảng này thì xóa (đứng yên lâu)
 */
data class StepMemoryConfig(
    val edgeYNorm: Float = 0.92f,
    val remindM: Double = 0.8,
    val clearBelowM: Double = -0.5,
    val maxYawChangeDeg: Double = 45.0,
    val maxIdleMs: Long = 15_000,
)

/** Một vật thuộc lớp step_memory đang thấy trong khung ở lần quan sát hiện tại. */
data class StepCandidate(val trackId: Int, val classId: Int, val yMax: Float, val dHorizM: Double?)

/** Một mối nguy hụt chân (H2) đang được nhớ, kèm khoảng cách còn lại ước tính. */
data class StepReminder(val trackId: Int, val classId: Int, val remainingM: Double, val createdNs: Long)

/**
 * Bộ nhớ vùng mù bước chân (tài liệu Pipeline, Bước 3):
 * ổ gà / cầu thang xuống / bậc thềm đi ra khỏi MÉP DƯỚI khung hình nghĩa là người dùng đang tiến lại gần
 * mà camera không còn thấy. Nhớ lại và trừ dần theo bước chân:
 *  - Khởi tạo remaining = d_min_ground (mặt đất gần nhất camera còn thấy).
 *  - Mỗi bước chân: remaining −= L_step.
 *  - Nhắc khi 0 < remaining ≤ 0.8 m.
 *  - Xóa khi remaining < −0.5 m (đã bước qua), quay hướng > 45°, hoặc 15 s không bước nào.
 *  - Vật xuất hiện lại trong khung thì xóa (camera đã thấy lại, không cần nhớ).
 */
class StepMemory(
    private val lStepM: Double,
    private val config: StepMemoryConfig = StepMemoryConfig(),
) {
    init {
        require(lStepM > 0) { "L_step phải > 0" }
    }

    private class Entry(val trackId: Int, val classId: Int, var remaining: Double, var yawStart: Double?, val createdNs: Long, var lastActivityNs: Long)

    private val lastSeen = HashMap<Int, StepCandidate>()
    private val entries = LinkedHashMap<Int, Entry>()

    val size: Int get() = entries.size

    /**
     * Gọi mỗi khung YOLO với các vật thuộc lớp step_memory đang thấy.
     * @param dMinGroundM  khoảng cách mặt đất gần nhất camera thấy (CameraGeometry.dMinGround)
     * @param yawDeg       hướng hiện tại nếu biết (từ sự kiện bước chân gần nhất)
     */
    fun observe(visible: List<StepCandidate>, tNs: Long, dMinGroundM: Double?, yawDeg: Double?) {
        val visibleIds = visible.mapTo(HashSet()) { it.trackId }
        // Vật vừa biến mất khỏi khung: nếu lần cuối nó ở sát mép dưới thì bắt đầu nhớ
        for ((id, last) in lastSeen) {
            if (id in visibleIds) continue
            if (last.yMax >= config.edgeYNorm) {
                val start = dMinGroundM ?: last.dHorizM ?: continue
                entries[id] = Entry(id, last.classId, start, yawDeg, tNs, tNs)
            }
        }
        lastSeen.clear()
        for (c in visible) {
            lastSeen[c.trackId] = c
            entries.remove(c.trackId)
        }
        expire(tNs)
    }

    /** Gọi mỗi khi cảm biến báo một bước chân. */
    fun onStep(tNs: Long, yawDeg: Double) {
        val it = entries.values.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val start = e.yawStart
            if (start == null) e.yawStart = yawDeg
            if (start != null && abs(angleDiff(yawDeg, start)) > config.maxYawChangeDeg) {
                it.remove()
                continue
            }
            e.remaining -= lStepM
            e.lastActivityNs = tNs
            if (e.remaining < config.clearBelowM) it.remove()
        }
    }

    /** Xóa các mục quá hạn (15 s không có bước chân). */
    fun expire(nowNs: Long) {
        entries.values.removeAll { nowNs - it.lastActivityNs > config.maxIdleMs * 1_000_000L }
    }

    /** Các mối nguy cần nhắc ngay bây giờ (0 < còn lại ≤ 0.8 m), gần nhất trước. */
    fun reminders(nowNs: Long): List<StepReminder> {
        expire(nowNs)
        return entries.values
            .filter { it.remaining > 0.0 && it.remaining <= config.remindM + 1e-9 } // 1e-9: bỏ qua sai số cộng trừ số thực
            .sortedBy { it.remaining }
            .map { StepReminder(it.trackId, it.classId, it.remaining, it.createdNs) }
    }

    /** Toàn bộ mục đang nhớ (kể cả chưa tới ngưỡng nhắc) – cho Debug Overlay. */
    fun snapshot(): List<StepReminder> = entries.values.map { StepReminder(it.trackId, it.classId, it.remaining, it.createdNs) }

    fun clear() {
        entries.clear()
        lastSeen.clear()
    }

    private fun angleDiff(a: Double, b: Double): Double {
        var d = (a - b) % 360.0
        if (d > 180) d -= 360.0
        if (d < -180) d += 360.0
        return d
    }
}
