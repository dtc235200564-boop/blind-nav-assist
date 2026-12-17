package vn.blindnav.core

import kotlin.math.cos
import kotlin.math.sin

/**
 * Dựng bản đồ độ sâu GIẢ LẬP cho test: mặt đất phẳng + các khối hộp, nhìn bằng camera đeo ngực.
 * Sinh ngược D_raw = (Z_c − b) / a để SpatialFusion / FreeSpaceAnalyzer hiệu chuẩn lại ra đúng Z_c.
 */
class SyntheticScene(
    val calib: CalibrationConfig = CalibrationConfig.SAMPLE,
    val pitchDeg: Double = 10.0,
    val hCamM: Double = 1.26,
    val env: Environment = Environment.OUTDOOR,
) {
    /** Khối hộp có mặt trước phẳng ở khoảng [forwardM] phía trước. Độ cao tính từ mặt đất. */
    data class Box(val forwardM: Double, val latMin: Double, val latMax: Double, val hMin: Double, val hMax: Double)

    val boxes = ArrayList<Box>()

    /** Mặt đất hạ thấp [dropM] kể từ [edgeForwardM] trở đi (bậc xuống / mép vỉa hè). */
    var dropEdgeForwardM: Double? = null
    var dropM: Double = 0.0

    fun render(w: Int = 120, h: Int = 160, skyM: Double = 40.0): DepthMap {
        val intr = calib.intrinsics
        val th = Math.toRadians(pitchDeg)
        val a = calib.affineFor(env)
        val out = FloatArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val rx = (((i + 0.5) / w) * intr.width - intr.cx) / intr.fx
            val ry = (((j + 0.5) / h) * intr.height - intr.cy) / intr.fy
            val f = cos(th) - ry * sin(th)
            val dn = sin(th) + ry * cos(th)
            var s = skyM
            if (dn > 1e-6) {
                var sg = hCamM / dn
                val edge = dropEdgeForwardM
                if (edge != null && sg * f > edge) sg = (hCamM + dropM) / dn
                s = minOf(s, sg)
            }
            for (b in boxes) {
                if (f <= 1e-6) continue
                val sb = b.forwardM / f
                val lat = sb * rx
                val above = hCamM - sb * dn
                if (lat in b.latMin..b.latMax && above in b.hMin..b.hMax && sb < s) s = sb
            }
            out[j * w + i] = ((s - a.b) / a.a).toFloat()
        }
        return DepthMap(out, w, h)
    }

    /** Khung YOLO chuẩn hóa bao trọn mặt trước của một khối hộp. */
    fun bboxOf(b: Box): BBox {
        val intr = calib.intrinsics
        val th = Math.toRadians(pitchDeg)
        fun project(lat: Double, above: Double): Pair<Double, Double> {
            val fwd = b.forwardM
            val down = hCamM - above
            // Đảo phép xoay pitch: Z_c = fwd·cos + down·sin, Y_c = −fwd·sin + down·cos
            val zc = fwd * cos(th) + down * sin(th)
            val yc = -fwd * sin(th) + down * cos(th)
            return (lat / zc * intr.fx + intr.cx) / intr.width to (yc / zc * intr.fy + intr.cy) / intr.height
        }
        val pts = listOf(project(b.latMin, b.hMin), project(b.latMax, b.hMin), project(b.latMin, b.hMax), project(b.latMax, b.hMax))
        return BBox(pts.minOf { it.first }.toFloat(), pts.minOf { it.second }.toFloat(), pts.maxOf { it.first }.toFloat(), pts.maxOf { it.second }.toFloat())
    }
}
