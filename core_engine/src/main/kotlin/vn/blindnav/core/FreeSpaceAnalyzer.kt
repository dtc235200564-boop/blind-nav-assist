package vn.blindnav.core

import kotlin.math.abs

/** Ba hành lang trước mặt người dùng: Trái / Giữa / Phải. */
enum class Zone { LEFT, CENTER, RIGHT }

/** Trạng thái một hành lang. Khoảng cách tính theo hướng đi (mét). */
data class ZoneState(
    val zone: Zone,
    /** true = không có vật cản và không hụt chân trong tầm nhìn trước [FreeSpaceConfig.lookaheadM]. */
    val free: Boolean,
    val nearestObstacleM: Double?,
    val nearestDropoffM: Double?,
)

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
    val nearPercentile: Double = 10.0,
    val sampleStep: Int = 2,
    val labeledBoxMargin: Float = 0.02f,
)

/**
 * Phân tích lối đi trống từ bản đồ độ sâu (tài liệu Pipeline, Bước 2):
 *  - Mỗi điểm mẫu -> hiệu chuẩn affine -> tọa độ thế giới (tiến, ngang, thấp hơn camera).
 *  - Nhô lên khỏi mặt đất ≥ 15 cm trong tầm 2.5 m: vật cản của hành lang tương ứng.
 *  - Thấp hơn mặt đất bình thường quá dropoff_delta_z_m: hụt chân (bậc xuống, hố) – H2.
 *  - Phần trên ảnh (y ≤ head_zone_max_y_norm), cao ≥ 1 m so với đất, trong 3 m, ở hành lang giữa,
 *    mà bên dưới vẫn trống: vật ngang đầu – H3.
 *  - Điểm vật cản không nằm trong khung YOLO nào: vật lạ không nhãn.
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
        val boxes = labeledBoxes.map { BBox(it.xMin - config.labeledBoxMargin, it.yMin - config.labeledBoxMargin, it.xMax + config.labeledBoxMargin, it.yMax + config.labeledBoxMargin) }
        val step = config.sampleStep.coerceAtLeast(1)

        var py = step / 2
        while (py < depth.height) {
            val yN = (py + 0.5) / depth.height
            var px = step / 2
            while (px < depth.width) {
                val raw = depth[px, py]
                px += step
                if (!(raw > 0f && raw.isFinite())) continue
                val zC = affine.apply(raw.toDouble())
                if (zC <= 0.05) continue
                val xN = (px - step + 0.5) / depth.width
                val p = CameraGeometry.pointFromDepth(xN, yN, zC, intr, pitchDeg)
                if (p.forward <= 0.0) continue
                val zoneIdx = zoneOf(p.lateral) ?: continue
                val above = hCamM - p.down
                val inHeadZone = yN <= calibration.headZoneMaxYNorm

                if (above >= config.obstacleMinHeightM && above <= config.obstacleMaxHeightM && p.forward <= config.lookaheadM) {
                    obstacles[zoneIdx].add(p.forward)
                    if (above < config.headMinHeightM) lowObstacles[zoneIdx].add(p.forward)
                    val inBox = boxes.any { xN >= it.xMin && xN <= it.xMax && yN >= it.yMin && yN <= it.yMax }
                    if (!inBox) unlabeled[zoneIdx].add(p.forward)
                }
                if (!inHeadZone && -above > calibration.dropoffDeltaZM) {
                    // Điểm đất thấp nằm SAU mép bậc. Tia nhìn này lẽ ra chạm mặt đất bình thường ở
                    // forward·h_cam/down: đó là vị trí mép bậc (chỗ hụt chân), dùng làm khoảng cách.
                    val edgeForward = p.forward * hCamM / p.down
                    if (edgeForward <= config.lookaheadM) dropoffs[zoneIdx].add(edgeForward)
                }
                if (inHeadZone && zoneIdx == Zone.CENTER.ordinal && above >= config.headMinHeightM &&
                    above <= config.obstacleMaxHeightM && p.horiz <= calibration.headHazardThresholdM
                ) {
                    head.add(p.horiz)
                }
            }
            py += step
        }

        fun near(b: Bucket): Double? = if (b.n >= config.minPixels) percentileInPlace(b.data, b.n, config.nearPercentile) else null

        val zones = Zone.entries.map { z ->
            val o = near(obstacles[z.ordinal])
            val d = near(dropoffs[z.ordinal])
            ZoneState(z, free = o == null && d == null, nearestObstacleM = o, nearestDropoffM = d)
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
