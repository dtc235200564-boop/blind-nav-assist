package vn.blindnav.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Bản đồ độ sâu thô D_raw từ model Depth (TV2/TV3), [width]×[height], hàng nối tiếp hàng (row-major).
 * Giá trị ≤ 0, NaN hoặc vô cực = không hợp lệ và bị bỏ qua.
 */
class DepthMap(val values: FloatArray, val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0) { "kích thước depth map phải > 0" }
        require(values.size >= width * height) { "depth map ngắn hơn width×height" }
    }

    operator fun get(x: Int, y: Int): Float = values[y * width + x]
}

/** Khoảng cách của một vật sau khi ghép YOLO + Depth. */
data class ObjectDistance(
    /** Độ sâu theo trục camera Z_c sau hiệu chuẩn affine, trước khi bù pitch (`depth.d_raw_m`). */
    val dRawM: Double,
    /** Khoảng cách ngang trên mặt đất từ Depth (`depth.d_horiz_m`). */
    val dHorizM: Double,
    /** Góc lệch so với hướng đi, âm = bên trái (`bearing_deg`). */
    val bearingDeg: Double,
    /** Khoảng cách theo Ground-Plane từ mép dưới khung (chỉ vật chạm đất và mép dưới còn trong ảnh). */
    val dGroundM: Double?,
    /** true = hai cách đo khớp nhau; false = lệch nhiều; null = không kiểm chéo được. */
    val groundCheckAgrees: Boolean?,
    /** Khoảng cách dùng để cảnh báo: dHoriz nếu khớp, lấy giá trị NHỎ HƠN nếu lệch (an toàn hơn). */
    val dFusedM: Double,
)

/**
 * @param groundTolAbsM / groundTolRel  hai cách đo được coi là khớp nếu lệch ≤ max(abs, rel × d)
 * @param bottomEdgeYNorm  mép dưới khung ≥ giá trị này thì chân vật đã ra ngoài ảnh: không dùng Ground-Plane
 * @param minDepthM        Z_c sau hiệu chuẩn nhỏ hơn giá trị này coi như không hợp lệ
 */
data class SpatialFusionConfig(
    val groundTolAbsM: Double = 0.5,
    val groundTolRel: Double = 0.3,
    val bottomEdgeYNorm: Float = 0.98f,
    val minDepthM: Double = 0.05,
)

/**
 * Tính khoảng cách ngang d_horiz cho một khung vật (tài liệu Pipeline, Bước 2–3):
 *  1. Lấy vùng lõi (roi_inner_ratio) ở giữa khung để tránh dính nền phía sau.
 *  2. Lấy phân vị roi_percentile (25) của D_raw trong vùng lõi.
 *  3. Hiệu chuẩn affine theo môi trường: Z_c = a·D_raw + b.
 *  4. Chiếu ngược tâm khung bằng intrinsics, xoay bù pitch -> d_horiz, bearing.
 *  5. Vật chạm đất: kiểm chéo bằng Ground-Plane từ mép dưới khung.
 */
class SpatialFusion(
    private val calibration: CalibrationConfig,
    private val config: SpatialFusionConfig = SpatialFusionConfig(),
) {
    private var scratch = DoubleArray(1024)

    /** Trả null nếu vùng lõi không có điểm độ sâu hợp lệ nào. */
    fun measure(
        bbox: BBox,
        depth: DepthMap,
        environment: Environment,
        pitchDeg: Double,
        hCamM: Double,
        groundContact: Boolean,
    ): ObjectDistance? {
        val b = bbox.clamped()
        val r = calibration.roiInnerRatio.toFloat()
        val hw = b.width * r / 2f
        val hh = b.height * r / 2f
        val cx = b.centerX
        val cy = b.centerY
        val x0 = floor((cx - hw) * depth.width).toInt().coerceIn(0, depth.width - 1)
        val x1 = max(x0, ceil((cx + hw) * depth.width).toInt() - 1).coerceIn(0, depth.width - 1)
        val y0 = floor((cy - hh) * depth.height).toInt().coerceIn(0, depth.height - 1)
        val y1 = max(y0, ceil((cy + hh) * depth.height).toInt() - 1).coerceIn(0, depth.height - 1)

        val need = (x1 - x0 + 1) * (y1 - y0 + 1)
        if (scratch.size < need) scratch = DoubleArray(need)
        var n = 0
        for (y in y0..y1) for (x in x0..x1) {
            val v = depth[x, y]
            if (v > 0f && v.isFinite()) scratch[n++] = v.toDouble()
        }
        if (n == 0) return null
        val dRaw = percentileInPlace(scratch, n, calibration.roiPercentile)
        val zC = calibration.affineFor(environment).apply(dRaw)
        if (zC < config.minDepthM) return null

        val intr = calibration.intrinsics
        val p = CameraGeometry.pointFromDepth(cx.toDouble(), cy.toDouble(), zC, intr, pitchDeg)
        val dHoriz = p.horiz
        val bearing = Math.toDegrees(atan2(p.lateral, max(1e-6, p.forward))).coerceIn(-90.0, 90.0)

        var dGround: Double? = null
        var agrees: Boolean? = null
        if (groundContact && b.yMax < config.bottomEdgeYNorm) {
            dGround = CameraGeometry.groundPoint(cx.toDouble(), b.yMax.toDouble(), hCamM, intr, pitchDeg)?.horiz
            if (dGround != null) agrees = abs(dGround - dHoriz) <= max(config.groundTolAbsM, config.groundTolRel * dHoriz)
        }
        val fused = if (agrees == false && dGround != null) min(dHoriz, dGround) else dHoriz
        return ObjectDistance(zC, dHoriz, bearing, dGround, agrees, fused)
    }
}
