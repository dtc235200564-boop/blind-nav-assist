package vn.blindnav.core

import kotlin.math.abs
import kotlin.math.sin

/**
 * @param corridorHalfWidthM   vật trong ±giá trị này quanh hướng đi là "trong hành lang" (vai + biên an toàn)
 * @param proximityM           Proximity: gần hơn giá trị này -> CRITICAL ngay
 * @param ttcMaxS              TTC ≤ giá trị này (đủ [confirmFrames] khung liên tiếp) -> cảnh báo
 * @param ttcCriticalS         TTC ≤ giá trị này -> nâng lên CRITICAL
 * @param lateralPerU          đổi tốc độ dịch ngang trong ảnh (u/s) sang m/s ở khoảng cách d: lat ≈ d·lateralPerU·u
 *                             (≈ chiều rộng ảnh / fx; BlindNavCoreEngine tự tính từ intrinsics)
 * @param crossingSpeedMps     vật dịch ngang nhanh hơn giá trị này là "cắt ngang" (H4)
 * @param maxConsiderM         vật xa hơn khoảng này không xét
 * @param depthConfirmFrames   vật lạ / hụt chân / ngang đầu mức HIGH phải thấy bấy nhiêu lần Depth liên tiếp
 */
data class RiskConfig(
    val corridorHalfWidthM: Double = 0.6,
    val proximityM: Double = 1.2,
    val ttcMaxS: Double = 2.5,
    val ttcCriticalS: Double = 1.5,
    val confirmFrames: Int = 3,
    val lateralPerU: Double = 0.86,
    val crossingSpeedMps: Double = 0.4,
    val maxConsiderM: Double = 6.0,
    val unlabeledCriticalM: Double = 1.2,
    val unlabeledHighM: Double = 2.0,
    val dropoffCriticalM: Double = 1.2,
    val dropoffHighM: Double = 2.5,
    val headCriticalM: Double = 1.5,
    val headHighM: Double = 3.0,
    val depthConfirmFrames: Int = 2,
    val guideStaticCenterObstacle: Boolean = false, // true = chỉ hướng Trái/Phải khi hành lang GIỮA có vật 1.2–2.5m và có bên trống
)

/** Một mối nguy ứng viên. AlertScheduler chọn đúng MỘT cái để phát. */
data class HazardCandidate(
    val key: String,
    val level: AlertLevel,
    val type: HazardType,
    val score: Double,
    /** Vật nằm ở đâu: LEFT / CENTER / RIGHT. */
    val direction: Direction,
    /** Clip nên phát: CRITICAL luôn là STOP; HIGH với vật cản tĩnh là hướng né nếu có bên trống. */
    val audio: AudioClip,
    val distanceM: Double?,
    val ttcS: Double?,
    val trackId: Int?,
    val frameId: Long?,
    /** Độ gấp trong cùng mức: 2 = Proximity (đã rất gần), 1 = TTC ngắn, 0 = thường. Tăng độ gấp được báo lại ngay. */
    val urgency: Int = 0,
)

/**
 * Chấm điểm nguy hiểm (tài liệu Pipeline, Bước 4).
 *
 * Mức cảnh báo:
 *  - CRITICAL: Proximity (vật trong hành lang ≤ 1.2 m, báo ngay); TTC ≤ 1.5 s đã xác nhận;
 *    vật lạ / hụt chân ≤ 1.2 m; vật ngang đầu ≤ 1.5 m.
 *  - HIGH: TTC ≤ 2.5 s đã xác nhận 3 khung; vật lạ ≤ 2.0 m; hụt chân ≤ 2.5 m; ngang đầu ≤ 3.0 m;
 *    ổ gà / bậc xuống đã ra khỏi khung còn ≤ 0.8 m (StepMemory).
 * Điểm (để xếp hạng trong cùng mức) = class_weight × hệ số khoảng cách × hệ số TTC × hệ số hướng.
 */
class RiskScorer(
    private val registry: ClassRegistry,
    private val config: RiskConfig = RiskConfig(),
) {
    private val assessors = HashMap<Int, CollisionAssessor>()
    private val depthStreaks = HashMap<String, Int>()
    private var lastFreeSpaceFrame: Long? = null

    fun forget(trackIds: Collection<Int>) {
        trackIds.forEach { assessors.remove(it) }
    }

    /**
     * @param objects    vật đã theo dõi (có khoảng cách nếu Depth đã đo được)
     * @param freeSpace  kết quả Depth mới nhất còn hạn (null nếu chưa có / đã cũ)
     * @param steps      nhắc từ StepMemory
     * @param assessObjects true khi gọi từ khung YOLO mới (đếm khung xác nhận TTC); false khi chỉ có Depth mới
     * @return các ứng viên, nguy hiểm nhất trước (mức cao trước, cùng mức thì điểm cao trước)
     */
    fun evaluate(
        objects: List<SpatialObject>,
        freeSpace: FreeSpaceState?,
        steps: List<StepReminder>,
        frameId: Long?,
        assessObjects: Boolean = true,
    ): List<HazardCandidate> {
        val out = ArrayList<HazardCandidate>()
        for (o in objects) objectCandidate(o, freeSpace, assessObjects)?.let(out::add)
        if (freeSpace != null) out += depthCandidates(freeSpace)
        for (s in steps) {
            val info = registry.infoOrDefault(s.classId)
            out += HazardCandidate(
                key = "step:${s.trackId}", level = AlertLevel.HIGH, type = HazardType.H2_DROP_OFF,
                score = info.riskWeight * distanceFactor(s.remainingM), direction = Direction.CENTER,
                audio = AudioClip.STOP, distanceM = s.remainingM, ttcS = null, trackId = s.trackId, frameId = frameId,
            )
        }
        return out.sortedWith(compareByDescending<HazardCandidate> { it.level.rank }.thenByDescending { it.score })
    }

    private fun objectCandidate(o: SpatialObject, fs: FreeSpaceState?, assess: Boolean): HazardCandidate? {
        val info = registry.infoOrDefault(o.classId)
        val trackId = o.trackId ?: return null
        val d = o.distanceM ?: return null
        if (!info.alertable || d > config.maxConsiderM) {
            assessors.remove(trackId)
            return null
        }
        val bearing = Math.toRadians(o.bearingDeg ?: 0.0)
        val lateral = d * sin(bearing)
        val ttc = o.motion?.ttcS
        val lateralSpeed = (o.motion?.uDot ?: 0.0) * d * config.lateralPerU
        val inCorridorNow = abs(lateral) <= config.corridorHalfWidthM
        val futureLateral = if (ttc != null) lateral + lateralSpeed * ttc else lateral
        // "Cắt hành lang": quãng di chuyển ngang từ bây giờ đến lúc tới nơi có đi qua hành lang không
        val w = config.corridorHalfWidthM
        val inCorridorForTtc = minOf(lateral, futureLateral) <= w && maxOf(lateral, futureLateral) >= -w

        val assessor = assessors.getOrPut(trackId) { CollisionAssessor(config.proximityM, config.ttcMaxS, config.confirmFrames) }
        // Proximity dùng lần đo Depth mới nhất (không qua bộ lọc) để không bị trễ
        val dProximity = if (inCorridorNow) (o.depth?.dHorizM ?: d) else null
        val col = if (assess) {
            assessor.assess(dProximity, ttc, inCorridorForTtc)
        } else {
            // Không có khung YOLO mới: không tăng bộ đếm TTC, chỉ xét Proximity / giữ kết quả đã xác nhận
            when {
                dProximity != null && dProximity <= config.proximityM -> CollisionLevel.PROXIMITY_CRITICAL
                assessor.ttcStreak >= config.confirmFrames && ttc != null && ttc <= config.ttcMaxS -> CollisionLevel.TTC_WARNING
                else -> CollisionLevel.NONE
            }
        }
        val level = when (col) {
            CollisionLevel.PROXIMITY_CRITICAL -> AlertLevel.CRITICAL
            CollisionLevel.TTC_WARNING -> if (ttc != null && ttc <= config.ttcCriticalS) AlertLevel.CRITICAL else AlertLevel.HIGH
            CollisionLevel.NONE -> return null
        }
        val type = when {
            info.stepMemory -> HazardType.H2_DROP_OFF
            abs(lateralSpeed) >= config.crossingSpeedMps -> HazardType.H4_MOVING_CROSSING
            else -> HazardType.H1_STATIC_OBSTACLE
        }
        val dir = when {
            lateral < -0.25 -> Direction.LEFT
            lateral > 0.25 -> Direction.RIGHT
            else -> Direction.CENTER
        }
        val score = info.riskWeight * distanceFactor(d) * ttcFactor(ttc) * (if (inCorridorNow) 1.0 else 0.6)
        return HazardCandidate(
            key = "track:$trackId", level = level, type = type, score = score, direction = dir,
            audio = audioFor(level, type, dir, lateral, fs), distanceM = d, ttcS = ttc, trackId = trackId, frameId = o.frameId,
            urgency = when {
                col == CollisionLevel.PROXIMITY_CRITICAL -> 2
                level == AlertLevel.CRITICAL -> 1
                else -> 0
            },
        )
    }

    private fun depthCandidates(fs: FreeSpaceState): List<HazardCandidate> {
        val newFrame = fs.frameId != lastFreeSpaceFrame
        lastFreeSpaceFrame = fs.frameId
        val out = ArrayList<HazardCandidate>()
        val seen = HashSet<String>()

        fun consider(key: String, d: Double?, criticalM: Double, highM: Double, type: HazardType, weight: Double) {
            if (d == null || d > highM) return
            seen += key
            val streak = if (newFrame) (depthStreaks[key] ?: 0) + 1 else (depthStreaks[key] ?: 1)
            depthStreaks[key] = streak
            val level = when {
                d <= criticalM -> AlertLevel.CRITICAL // gần: báo ngay, không chờ xác nhận
                streak >= config.depthConfirmFrames -> AlertLevel.HIGH
                else -> return
            }
            val audio = if (type == HazardType.H1_STATIC_OBSTACLE) audioFor(level, type, Direction.CENTER, 0.0, fs) else AudioClip.STOP
            out += HazardCandidate(
                key, level, type, weight * distanceFactor(d), Direction.CENTER, audio, d, null, null, fs.frameId,
                urgency = if (level == AlertLevel.CRITICAL) 2 else 0,
            )
        }

        val center = fs.zone(Zone.CENTER)
        consider("dropoff", center.nearestDropoffM, config.dropoffCriticalM, config.dropoffHighM, HazardType.H2_DROP_OFF, 1.5)
        consider("head", fs.headHazard?.distanceM, config.headCriticalM, config.headHighM, HazardType.H3_HEAD_LEVEL, 1.2)
        consider(
            "unlabeled", fs.unlabeled.firstOrNull { it.zone == Zone.CENTER }?.distanceM,
            config.unlabeledCriticalM, config.unlabeledHighM, HazardType.H1_STATIC_OBSTACLE, 1.0,
        )
        if (config.guideStaticCenterObstacle) {
            val centerObs = center.nearestObstacleM
            val escapeClip = when {
                fs.zone(Zone.LEFT).free && !fs.zone(Zone.RIGHT).free -> AudioClip.LEFT
                fs.zone(Zone.RIGHT).free && !fs.zone(Zone.LEFT).free -> AudioClip.RIGHT
                fs.zone(Zone.LEFT).free && fs.zone(Zone.RIGHT).free -> AudioClip.RIGHT
                else -> null
            }
            if (centerObs != null && centerObs > config.unlabeledCriticalM && centerObs <= 2.5 && escapeClip != null) {
                val key = "center_guide"
                seen += key
                val streak = if (newFrame) (depthStreaks[key] ?: 0) + 1 else (depthStreaks[key] ?: 1)
                depthStreaks[key] = streak
                if (streak >= config.depthConfirmFrames) {
                    out += HazardCandidate(
                        key = key,
                        level = AlertLevel.HIGH,
                        type = HazardType.H1_STATIC_OBSTACLE,
                        score = 0.9 * distanceFactor(centerObs),
                        direction = Direction.CENTER,
                        audio = escapeClip,
                        distanceM = centerObs,
                        ttcS = null,
                        trackId = null,
                        frameId = fs.frameId,
                        urgency = 0,
                    )
                }
            }
        }
        if (newFrame) depthStreaks.keys.retainAll(seen)
        return out
    }

    /** CRITICAL -> "Dừng!". HIGH vật cản tĩnh -> hướng né về bên còn trống; không chắc chắn -> "Dừng!". */
    private fun audioFor(level: AlertLevel, type: HazardType, dir: Direction, lateral: Double, fs: FreeSpaceState?): AudioClip {
        if (level != AlertLevel.HIGH || type != HazardType.H1_STATIC_OBSTACLE || fs == null) return AudioClip.STOP
        val leftFree = fs.zone(Zone.LEFT).free
        val rightFree = fs.zone(Zone.RIGHT).free
        val preferRight = when (dir) {
            Direction.LEFT -> true
            Direction.RIGHT -> false
            else -> lateral <= 0.0 // vật lệch trái (hoặc chính giữa) thì né sang phải
        }
        return when {
            preferRight && rightFree -> AudioClip.RIGHT
            !preferRight && leftFree -> AudioClip.LEFT
            rightFree -> AudioClip.RIGHT
            leftFree -> AudioClip.LEFT
            else -> AudioClip.STOP
        }
    }

    private fun distanceFactor(d: Double) = 1.0 + ((config.maxConsiderM - d) / config.maxConsiderM).coerceIn(0.0, 1.0)

    private fun ttcFactor(ttc: Double?) = if (ttc == null) 1.0 else 1.0 + ((config.ttcMaxS - ttc) / config.ttcMaxS).coerceIn(0.0, 1.0)
}
