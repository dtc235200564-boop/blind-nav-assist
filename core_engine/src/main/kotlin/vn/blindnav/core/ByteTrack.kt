package vn.blindnav.core

/**
 * Cấu hình ByteTrack nhẹ.
 *
 * @param highThresh       khung có độ tin cậy ≥ giá trị này là "khung chắc" (ghép vòng 1)
 * @param lowThresh        khung từ lowThresh đến dưới highThresh là "khung yếu": chỉ dùng để giữ track cũ (vòng 2)
 * @param newTrackThresh   chỉ khung chắc có độ tin cậy ≥ giá trị này mới được mở track mới
 * @param minIouHigh       IoU tối thiểu khi ghép vòng 1
 * @param minIouLow        IoU tối thiểu khi ghép vòng 2 (chặt hơn, vì khung yếu dễ là nhiễu)
 * @param maxLostFrames    giữ track đã mất dấu tối đa bấy nhiêu khung trước khi xóa
 * @param minHits          track phải được thấy bấy nhiêu khung mới được xuất ra (chống nhiễu 1 khung)
 */
data class ByteTrackConfig(
    val highThresh: Float = 0.5f,
    val lowThresh: Float = 0.1f,
    val newTrackThresh: Float = 0.6f,
    val minIouHigh: Float = 0.2f,
    val minIouLow: Float = 0.5f,
    val maxLostFrames: Int = 30,
    val minHits: Int = 2,
) {
    init {
        require(lowThresh in 0f..highThresh) { "cần 0 ≤ lowThresh ≤ highThresh" }
        require(maxLostFrames >= 0 && minHits >= 1) { "maxLostFrames ≥ 0, minHits ≥ 1" }
    }
}

/** Một vật đang được theo dõi, đầu ra của [ByteTrack.update]. */
data class Track(
    val trackId: Int,
    val classId: Int,
    val confidence: Float,
    val bbox: BBox,
    /** Số khung đã được thấy. */
    val hits: Int,
)

/**
 * ByteTrack rút gọn (Kotlin thuần), gán `track_id` ổn định cho từng vật qua các khung hình.
 *
 * Mỗi khung:
 *  1. Dự đoán vị trí mới của mỗi track (vận tốc không đổi của tâm khung).
 *  2. Vòng 1: ghép khung chắc với mọi track (kể cả track đang mất dấu) theo IoU, cùng class.
 *  3. Vòng 2: ghép khung yếu với các track còn lại chưa mất dấu (ý tưởng chính của ByteTrack:
 *     vật bị che một phần làm độ tin cậy tụt vẫn giữ được track_id).
 *  4. Track không được ghép: tăng số khung mất dấu; quá [ByteTrackConfig.maxLostFrames] thì xóa.
 *     Track còn non (chưa đủ minHits) mà mất dấu thì xóa luôn.
 *  5. Khung chắc chưa ghép được và đủ newTrackThresh: mở track mới.
 *
 * Ghép theo kiểu tham lam (cặp IoU cao nhất trước) – đủ tốt với vài chục vật mỗi khung.
 * Không an toàn đa luồng: gọi từ một luồng (BlindNavCoreEngine đã khóa sẵn).
 */
class ByteTrack(private val config: ByteTrackConfig = ByteTrackConfig()) {
    private class State(
        val id: Int,
        val classId: Int,
        var bbox: BBox,
        var confidence: Float,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var hits: Int = 1,
        var lost: Int = 0,
    ) {
        fun predicted(): BBox = bbox.shifted(vx * (lost + 1), vy * (lost + 1))
    }

    private val tracks = ArrayList<State>()
    private var nextId = 1
    private var removedThisFrame: List<Int> = emptyList()

    /** Các track_id vừa bị xóa ở lần [update] gần nhất (để dọn Kalman tương ứng). */
    val removedIds: List<Int> get() = removedThisFrame

    /** Số track đang giữ (kể cả đang mất dấu). */
    val activeCount: Int get() = tracks.size

    fun update(detections: List<RawDetection>): List<Track> {
        val high = detections.filter { it.confidence >= config.highThresh }
        val low = detections.filter { it.confidence >= config.lowThresh && it.confidence < config.highThresh }
        val matched = HashSet<State>()

        // Vòng 1: khung chắc <-> mọi track
        val unmatchedHigh = associate(high, tracks.toList(), config.minIouHigh, matched)
        // Vòng 2: khung yếu <-> track chưa ghép và đang thấy (không mất dấu)
        associate(low, tracks.filter { it !in matched && it.lost == 0 }, config.minIouLow, matched)

        val removed = ArrayList<Int>()
        val it = tracks.iterator()
        while (it.hasNext()) {
            val t = it.next()
            if (t in matched) continue
            t.lost++
            if (t.hits < config.minHits || t.lost > config.maxLostFrames) {
                removed.add(t.id)
                it.remove()
            }
        }
        for (d in unmatchedHigh) {
            if (d.confidence >= config.newTrackThresh) {
                val s = State(nextId++, d.classId, d.bbox, d.confidence)
                tracks.add(s)
                matched.add(s)
            }
        }
        removedThisFrame = removed
        return tracks
            .filter { it in matched && it.hits >= config.minHits }
            .map { Track(it.id, it.classId, it.confidence, it.bbox, it.hits) }
    }

    fun reset() {
        tracks.clear()
        removedThisFrame = emptyList()
    }

    /** Ghép tham lam; trả về các khung chưa ghép được. */
    private fun associate(dets: List<RawDetection>, candidates: List<State>, minIou: Float, matched: MutableSet<State>): List<RawDetection> {
        if (dets.isEmpty()) return dets
        val pairs = ArrayList<Triple<Float, Int, State>>()
        val predicted = candidates.associateWith { it.predicted() }
        for ((di, d) in dets.withIndex()) {
            val box = d.bbox
            for (t in candidates) {
                if (t.classId != d.classId || t in matched) continue
                val iou = box.iou(predicted.getValue(t))
                if (iou >= minIou) pairs.add(Triple(iou, di, t))
            }
        }
        pairs.sortByDescending { it.first }
        val usedDet = BooleanArray(dets.size)
        for ((_, di, t) in pairs) {
            if (usedDet[di] || t in matched) continue
            usedDet[di] = true
            matched.add(t)
            val d = dets[di]
            val steps = t.lost + 1
            val nb = d.bbox
            val nvx = (nb.centerX - t.bbox.centerX) / steps
            val nvy = (nb.centerY - t.bbox.centerY) / steps
            t.vx = 0.5f * t.vx + 0.5f * nvx
            t.vy = 0.5f * t.vy + 0.5f * nvy
            t.bbox = nb
            t.confidence = d.confidence
            t.hits++
            t.lost = 0
        }
        return dets.filterIndexed { i, _ -> !usedDet[i] }
    }
}
