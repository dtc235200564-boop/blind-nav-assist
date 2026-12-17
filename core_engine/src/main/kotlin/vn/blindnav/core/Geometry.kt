package vn.blindnav.core

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Khung bao vật thể, tọa độ CHUẨN HÓA 0..1 theo ảnh đã xoay về Portrait
 * (0 = mép trái / mép trên, 1 = mép phải / mép dưới), khớp `bbox` trong spatial_object.schema.json.
 */
data class BBox(val xMin: Float, val yMin: Float, val xMax: Float, val yMax: Float) {
    val width: Float get() = max(0f, xMax - xMin)
    val height: Float get() = max(0f, yMax - yMin)
    val area: Float get() = width * height
    val centerX: Float get() = (xMin + xMax) / 2f
    val centerY: Float get() = (yMin + yMax) / 2f

    fun shifted(dx: Float, dy: Float) = BBox(xMin + dx, yMin + dy, xMax + dx, yMax + dy)

    /** Kẹp về khoảng 0..1 (dùng trước khi xuất ra contracts). */
    fun clamped() = BBox(xMin.coerceIn(0f, 1f), yMin.coerceIn(0f, 1f), xMax.coerceIn(0f, 1f), yMax.coerceIn(0f, 1f))

    /** Intersection-over-Union: 1 = trùng khít, 0 = không chạm nhau. */
    fun iou(other: BBox): Float {
        val ix = max(0f, min(xMax, other.xMax) - max(xMin, other.xMin))
        val iy = max(0f, min(yMax, other.yMax) - max(yMin, other.yMin))
        val inter = ix * iy
        val union = area + other.area - inter
        return if (union <= 0f) 0f else inter / union
    }
}

/** Một khung YOLO thô (chưa có track_id) do TV3 đưa vào. Tọa độ chuẩn hóa 0..1. */
data class RawDetection(
    val classId: Int,
    val confidence: Float,
    val xMin: Float,
    val yMin: Float,
    val xMax: Float,
    val yMax: Float,
) {
    val bbox: BBox get() = BBox(xMin, yMin, xMax, yMax)
}

/** Một điểm trong hệ tọa độ người đi (mét): tiến về trước, lệch ngang (dương = bên phải), thấp hơn camera. */
data class WorldPoint(val forward: Double, val lateral: Double, val down: Double) {
    /** Khoảng cách ngang trên mặt đất d_horiz = sqrt(X² + Z_horiz²). */
    val horiz: Double get() = hypot(forward, lateral)
}

/**
 * Hình học camera đeo ngực (tài liệu Pipeline, Bước 2):
 *  - Điểm ảnh (u, v) + độ sâu camera Z_c -> X_c = (u − cx)/fx·Z_c, Y_c = (v − cy)/fy·Z_c
 *  - Xoay bù pitch (camera chúc xuống pitch độ, pitch DƯƠNG = chúc xuống):
 *      Z_horiz = Z_c·cos(pitch) − Y_c·sin(pitch)
 *      down    = Z_c·sin(pitch) + Y_c·cos(pitch)
 *      d_horiz = sqrt(X_c² + Z_horiz²)
 *
 * Tọa độ ảnh truyền vào là chuẩn hóa 0..1, được nhân với kích thước của [Intrinsics]. Giả định: bản đồ độ sâu
 * phủ đúng toàn bộ khung ảnh (resize thẳng, không viền đen). Nếu TV3 dùng letterbox thì phải bỏ viền trước.
 */
object CameraGeometry {
    private fun rad(deg: Double) = Math.toRadians(deg)

    fun pointFromDepth(xNorm: Double, yNorm: Double, zC: Double, intr: Intrinsics, pitchDeg: Double): WorldPoint {
        val xc = (xNorm * intr.width - intr.cx) / intr.fx * zC
        val yc = (yNorm * intr.height - intr.cy) / intr.fy * zC
        val th = rad(pitchDeg)
        return WorldPoint(
            forward = zC * cos(th) - yc * sin(th),
            lateral = xc,
            down = zC * sin(th) + yc * cos(th),
        )
    }

    /**
     * Ground-Plane: giả sử điểm ảnh nằm trên mặt đất phẳng thấp hơn camera [hCamM] mét.
     * Trả null nếu tia nhìn không cắt mặt đất (nhìn ngang hoặc lên trời).
     */
    fun groundPoint(xNorm: Double, yNorm: Double, hCamM: Double, intr: Intrinsics, pitchDeg: Double): WorldPoint? {
        val rx = (xNorm * intr.width - intr.cx) / intr.fx
        val ry = (yNorm * intr.height - intr.cy) / intr.fy
        val th = rad(pitchDeg)
        val f = cos(th) - ry * sin(th)
        val dn = sin(th) + ry * cos(th)
        if (dn <= 1e-3) return null
        val s = hCamM / dn
        return WorldPoint(forward = s * f, lateral = s * rx, down = hCamM)
    }

    /**
     * d_min_ground: khoảng cách mặt đất gần nhất camera còn nhìn thấy (mép dưới, giữa ảnh).
     * Vật chạm đất ra khỏi mép dưới khung thì đang cách khoảng này – dùng để khởi tạo [StepMemory].
     */
    fun dMinGround(hCamM: Double, intr: Intrinsics, pitchDeg: Double): Double? =
        groundPoint(0.5, 1.0, hCamM, intr, pitchDeg)?.horiz
}

/** Phân vị [p] (0..100) của mảng, nội suy tuyến tính. Mảng được sắp xếp tại chỗ. */
internal fun percentileInPlace(values: DoubleArray, count: Int, p: Double): Double {
    require(count > 0) { "cần ít nhất 1 giá trị" }
    java.util.Arrays.sort(values, 0, count)
    val pos = (p.coerceIn(0.0, 100.0) / 100.0) * (count - 1)
    val lo = pos.toInt()
    val hi = min(lo + 1, count - 1)
    val frac = pos - lo
    return values[lo] + (values[hi] - values[lo]) * frac
}
