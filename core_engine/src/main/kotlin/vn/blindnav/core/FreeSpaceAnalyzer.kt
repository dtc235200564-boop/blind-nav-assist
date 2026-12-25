package vn.blindnav.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Ba hành lang trước mặt người dùng: Trái / Giữa / Phải. */
enum class Zone { LEFT, CENTER, RIGHT }

/** FREE = đã nhìn đủ và trống; BLOCKED = có vật cản / hụt chân; UNKNOWN = Depth thiếu, KHÔNG được coi là trống. */
enum class ZoneStatus { FREE, BLOCKED, UNKNOWN }

/** Trạng thái một hành lang. Khoảng cách tính theo hướng đi (mét). */
data class ZoneState(
    val zone: Zone,
    /**
     * true = Depth đủ dữ liệu VÀ không có vật cản, không hụt chân trước [FreeSpaceConfig.lookaheadM].
     * false = bị chặn HOẶC chưa biết; phân biệt bằng [status].
     */
    val free: Boolean,
    val nearestObstacleM: Double?,
    val nearestDropoffM: Double?,
) {
    val status: ZoneStatus
        get() = when {
            nearestObstacleM != null || nearestDropoffM != null -> ZoneStatus.BLOCKED
            free -> ZoneStatus.FREE
            else -> ZoneStatus.UNKNOWN
        }
}

/** Vật cản do Depth phát hiện mà YOLO không gắn nhãn được (vật lạ), hoặc vật ngang đầu (H3). */
data class DepthHazard(val zone: Zone, val distanceM: Double)

data class FreeSpaceState(
    val frameId: Long,
    val timestampNs: Long,
    val zones: List<ZoneState>,
    /** Vật ngang đầu gần nhất trong hành lang giữa (H3), null nếu không có. */
    val headHazard: DepthHazard?,
    /** Vật cản không nằm trong khung YOLO nào, mỗi hành lang tối đa một mục (gần nhất). */
    val unlabeled: List<DepthHazard>,
) {
    fun zone(z: Zone): ZoneState = zones.first { it.zone == z }

    /** Bên duy nhất còn trống (LEFT/RIGHT); null nếu cả hai cùng trống hoặc cùng bị chặn. */
    fun bestSide(): Zone? {
        val l = zone(Zone.LEFT)
        val r = zone(Zone.RIGHT)
        return when {
            l.free && r.free -> null // cả hai trống: để RiskScorer chọn theo vị trí vật
            l.free -> Zone.LEFT
            r.free -> Zone.RIGHT
            else -> null
        }
    }

    companion object {
        /** Trạng thái "chưa biết" khi chưa có Depth: coi như không chắc chắn trống bên nào. */
        fun unknown(frameId: Long = -1, tNs: Long = 0) = FreeSpaceState(
            frameId,
            tNs,
            Zone.entries.map { ZoneState(it, free = false, nearestObstacleM = null, nearestDropoffM = null) },
            headHazard = null,
            unlabeled = emptyList(),
        )
    }
}

/**
 * @param corridorHalfWidthM  hành lang giữa rộng ±giá trị này quanh hướng đi (vai người ~0.4 m)
 * @param zoneOuterM          hành lang trái/phải tính tới khoảng lệch ngang này
 * @param lookaheadM          chỉ xét vật cản / hụt chân trong khoảng này phía trước
 * @param obstacleMinHeightM  nhô cao hơn mặt đất từ giá trị này mới là vật cản (thấp hơn = mặt đường gồ ghề)
 * @param obstacleMaxHeightM  cao hơn giá trị này (trần, mái cao) thì bỏ qua
 * @param headMinHeightM      vật ở cao từ giá trị này trở lên so với mặt đất là "ngang đầu" (gậy không chạm)
 * @param minPixels           cần ít nhất bấy nhiêu điểm mẫu mới tính là có vật (chống nhiễu lẻ tẻ)
 * @param nearPercentile      khoảng cách của vùng = phân vị này của các điểm (10 = gần nhất nhưng bỏ điểm nhiễu)
 * @param minCoverage         tỉ lệ điểm Depth hợp lệ tối thiểu (riêng phần mặt đất và riêng phần phía trên) để dám
 *                            kết luận một hành lang là trống; thấp hơn = UNKNOWN
 * @param sampleStep          lấy mẫu mỗi bấy nhiêu pixel của depth map
 */
data class FreeSpaceConfig(
    val corridorHalfWidthM: Double = 0.4,
    val zoneOuterM: Double = 1.2,
    val lookaheadM: Double = 2.5,
    val obstacleMinHeightM: Double = 0.15,
    val obstacleMaxHeightM: Double = 2.2,
    val headMinHeightM: Double = 1.0,
    val minPixels: Int = 6,
    val dropoffMinPixels: Int = 0, // <= 0 thì dùng chung minPixels (tăng lên trên depth map 384x384 để chống báo ổ gà giả)
    val enableDropoffDetection: Boolean = true, // false khi Depth chưa hiệu chuẩn affine thực địa (tránh HỤT giả trên đường phẳng)
    val enableHeadHazardDetection: Boolean = true, // false khi Depth chưa hiệu chuẩn affine thực địa (tránh H3 giả vào cây/trời)
    val nearPercentile: Double = 10.0,
    val sampleStep: Int = 2,
    val labeledBoxMargin: Float = 0.02f,
    val minCoverage: Double = 0.6,
)

/**
 * Phân tích lối đi trống từ bản đồ độ sâu (tài liệu Pipeline, Bước 2):
 *  - Mỗi điểm mẫu -> hiệu chuẩn affine -> tọa độ thế giới (tiến, ngang, thấp hơn camera).
 *  - Nhô lên khỏi mặt đất ≥ 15 cm trong tầm 2.5 m: vật cản của hành lang tương ứng.
 *  - Thấp hơn mặt đất bình thường quá dropoff_delta_z_m: hụt chân (bậc xuống, hố) – H2.
 *  - Phần trên ảnh (y ≤ head_zone_max_y_norm), cao ≥ 1 m so với đất, trong 3 m, ở hành lang giữa,
 *    mà bên dưới vẫn trống: vật ngang đầu – H3.
 *  - Điểm vật cản không nằm trong khung YOLO nào: vật lạ không nhãn.
 *  - Depth bị 0/NaN quá nhiều ở một hành lang: UNKNOWN, không bao giờ coi là trống (không chỉ người dùng né sang đó).
 */
class FreeSpaceAnalyzer(
    private val calibration: CalibrationConfig,
    private val config: FreeSpaceConfig = FreeSpaceConfig(),
) {
    private class Bucket {
        var data = DoubleArray(256)
        var n = 0

        fun add(v: Double) {
            if (n == data.size) data = data.copyOf(n * 2)
            data[n++] = v
        }
    }

    /** Đếm tia nhìn đi qua một hành lang: tổng số tia và số tia có Depth hợp lệ. */
    private class Coverage {
        var total = 0
        var valid = 0

        fun add(ok: Boolean) {
            total++
            if (ok) valid++
        }

        fun ratio() = if (total == 0) 0.0 else valid.toDouble() / total
    }

    fun analyze(
        depth: DepthMap,
        environment: Environment,
        pitchDeg: Double,
        hCamM: Double,
        labeledBoxes: List<BBox> = emptyList(),
        frameId: Long = -1,
        timestampNs: Long = 0,
    ): FreeSpaceState {
        val intr = calibration.intrinsics
        val affine = calibration.affineFor(environment)
        val nZ = Zone.entries.size
        val obstacles = Array(nZ) { Bucket() }
        val lowObstacles = Array(nZ) { Bucket() } // vật cản phần thấp (< headMinHeight), để loại trừ H3
        val dropoffs = Array(nZ) { Bucket() }
        val unlabeled = Array(nZ) { Bucket() }
        val head = Bucket()
        val groundCoverage = Array(nZ) { Coverage() }
        val upperCoverage = Array(nZ) { Coverage() }
        val cosP = cos(Math.toRadians(pitchDeg))
        val sinP = sin(Math.toRadians(pitchDeg))
        val boxes = labeledBoxes.map { BBox(it.xMin - config.labeledBoxMargin, it.yMin - config.labeledBoxMargin, it.xMax + config.labeledBoxMargin, it.yMax + config.labeledBoxMargin) }
        val step = config.sampleStep.coerceAtLeast(1)

        var py = step / 2
        while (py < depth.height) {
            val yN = (py + 0.5) / depth.height
            var px = step / 2
            while (px < depth.width) {
                val raw = depth[px, py]
                px += step
                val xN = (px - step + 0.5) / depth.width
                val zC = if (raw > 0f && raw.isFinite()) affine.apply(raw.toDouble()) else 0.0
                val valid = zC > 0.05

                // Điểm hỏng không có khoảng cách nên phải suy ra nó THUỘC hành lang nào từ hướng tia nhìn:
                // tia chạm mặt đất trong tầm nhìn -> phần mặt đất; còn lại xét tại đúng khoảng lookahead.
                val rx = (xN * intr.width - intr.cx) / intr.fx
                val ry = (yN * intr.height - intr.cy) / intr.fy
                val rayForward = cosP - ry * sinP
                val rayDown = sinP + ry * cosP
                if (rayForward > 1e-6) {
                    val hitsGround = rayDown > 1e-6 && hCamM / rayDown * rayForward <= config.lookaheadM
                    val scale = if (hitsGround) hCamM / rayDown else config.lookaheadM / rayForward
                    if (hitsGround || hCamM - scale * rayDown <= config.obstacleMaxHeightM) {
                        zoneOf(scale * rx)?.let { (if (hitsGround) groundCoverage else upperCoverage)[it].add(valid) }
                    }
                }
                if (!valid) continue
                val forward = zC * rayForward
                if (forward <= 0.0) continue
                val lateral = zC * rx
                val zoneIdx = zoneOf(lateral) ?: continue
                val down = zC * rayDown
                val above = hCamM - down
                val inHeadZone = yN <= calibration.headZoneMaxYNorm

                if (above >= config.obstacleMinHeightM && above <= config.obstacleMaxHeightM && forward <= config.lookaheadM) {
                    obstacles[zoneIdx].add(forward)
                    if (above < config.headMinHeightM) lowObstacles[zoneIdx].add(forward)
                    val inBox = boxes.any { xN >= it.xMin && xN <= it.xMax && yN >= it.yMin && yN <= it.yMax }
                    if (!inBox) unlabeled[zoneIdx].add(forward)
                }
                if (config.enableDropoffDetection && !inHeadZone && -above > calibration.dropoffDeltaZM) {
                    // Điểm đất thấp nằm SAU mép bậc. Tia nhìn này lẽ ra chạm mặt đất bình thường ở
                    // forward·h_cam/down: đó là vị trí mép bậc (chỗ hụt chân), dùng làm khoảng cách.
                    val edgeForward = forward * hCamM / down
                    if (edgeForward <= config.lookaheadM) dropoffs[zoneIdx].add(edgeForward)
                }
                if (config.enableHeadHazardDetection && inHeadZone && zoneIdx == Zone.CENTER.ordinal &&
                    above >= config.headMinHeightM && above <= config.obstacleMaxHeightM
                ) {
                    val horiz = hypot(forward, lateral)
                    if (horiz <= calibration.headHazardThresholdM) head.add(horiz)
                }
            }
            py += step
        }

        fun near(b: Bucket, minPx: Int = config.minPixels): Double? =
            if (b.n >= minPx) percentileInPlace(b.data, b.n, config.nearPercentile) else null

        val dropoffMinPx = if (config.dropoffMinPixels > 0) config.dropoffMinPixels else config.minPixels
        val zones = Zone.entries.map { z ->
            val o = near(obstacles[z.ordinal])
            val d = near(dropoffs[z.ordinal], dropoffMinPx)
            val ground = groundCoverage[z.ordinal]
            val seen = ground.total >= config.minPixels && ground.ratio() >= config.minCoverage &&
                upperCoverage[z.ordinal].ratio() >= config.minCoverage
            ZoneState(z, free = seen && o == null && d == null, nearestObstacleM = o, nearestDropoffM = d)
        }
        // H3 chỉ khi bên dưới vật ngang đầu vẫn trống (không phải một vật cản cao từ đất lên như người, tường)
        val headD = near(head)
        val lowCenter = near(lowObstacles[Zone.CENTER.ordinal])
        val headHazard = if (headD != null && (lowCenter == null || lowCenter > headD + 0.5)) DepthHazard(Zone.CENTER, headD) else null
        val unl = Zone.entries.mapNotNull { z -> near(unlabeled[z.ordinal])?.let { DepthHazard(z, it) } }
        return FreeSpaceState(frameId, timestampNs, zones, headHazard, unl)
    }

    private fun zoneOf(lateral: Double): Int? = when {
        abs(lateral) <= config.corridorHalfWidthM -> Zone.CENTER.ordinal
        lateral < -config.corridorHalfWidthM && lateral >= -config.zoneOuterM -> Zone.LEFT.ordinal
        lateral > config.corridorHalfWidthM && lateral <= config.zoneOuterM -> Zone.RIGHT.ordinal
        else -> null
    }
}
