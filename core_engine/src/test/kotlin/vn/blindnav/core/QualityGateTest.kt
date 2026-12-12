package vn.blindnav.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Test bằng ảnh tổng hợp (tạo bằng code) để không cần file ảnh thật:
 *  - "ảnh tốt": bàn cờ sáng/tối -> nhiều cạnh sắc, độ sáng vừa
 *  - "ảnh tối", "ảnh che lens", "ảnh mờ": biến thể của nó
 */
class QualityGateTest {

    private val w = 64
    private val h = 48
    private val gate = QualityGate()
    private val okPitch = 10.0
    private val okRoll = 0.0

    /** Bàn cờ ô 4x4, hai mức sáng [lo] và [hi]. */
    private fun checkerboard(lo: Int, hi: Int, cell: Int = 4): ByteArray =
        ByteArray(w * h) { i ->
            val x = i % w; val y = i / w
            (if ((x / cell + y / cell) % 2 == 0) lo else hi).toByte()
        }

    /** Dải sáng dần rất mượt: có tương phản nhưng gần như không có cạnh -> mờ. */
    private fun smoothGradient(): ByteArray =
        ByteArray(w * h) { i -> (60 + (i % w) * 120 / w).toByte() }

    /** Gần như một màu, có chút nhiễu nhỏ: giống lens bị ngón tay che. */
    private fun nearlyUniform(level: Int): ByteArray {
        val rnd = Random(42)
        return ByteArray(w * h) { (level + rnd.nextInt(-2, 3)).coerceIn(0, 255).toByte() }
    }

    @Test
    fun `anh tot thi qua cong`() {
        val r = gate.check(checkerboard(60, 200), w, h, okPitch, okRoll)
        assertTrue(r.passed, "phải qua cổng, nhận $r")
        assertNull(r.reason)
    }

    @Test
    fun `may nghieng doc qua muc thi bao TILT`() {
        val r = gate.check(checkerboard(60, 200), w, h, pitchDeg = 50.0, rollDeg = okRoll)
        assertEquals(RejectReason.TILT, r.reason)
    }

    @Test
    fun `may nghieng ngang qua muc thi bao TILT`() {
        val r = gate.check(checkerboard(60, 200), w, h, pitchDeg = okPitch, rollDeg = -40.0)
        assertEquals(RejectReason.TILT, r.reason)
    }

    @Test
    fun `nghieng nhe trong nguong thi van qua`() {
        val r = gate.check(checkerboard(60, 200), w, h, pitchDeg = 40.0, rollDeg = 30.0)
        assertTrue(r.passed)
    }

    @Test
    fun `che lens thi bao LENS_COVERED`() {
        val r = gate.check(nearlyUniform(120), w, h, okPitch, okRoll)
        assertEquals(RejectReason.LENS_COVERED, r.reason)
    }

    @Test
    fun `che lens toi den cung bao LENS_COVERED chu khong phai DARK`() {
        val r = gate.check(nearlyUniform(5), w, h, okPitch, okRoll)
        assertEquals(RejectReason.LENS_COVERED, r.reason)
    }

    @Test
    fun `qua toi thi bao DARK`() {
        val r = gate.check(checkerboard(2, 40), w, h, okPitch, okRoll)
        assertEquals(RejectReason.DARK, r.reason)
    }

    @Test
    fun `anh mo thi bao BLUR`() {
        val r = gate.check(smoothGradient(), w, h, okPitch, okRoll)
        assertEquals(RejectReason.BLUR, r.reason)
    }

    @Test
    fun `xu ly duoc rowStride co padding nhu CameraX`() {
        val stride = w + 16
        val good = checkerboard(60, 200)
        val padded = ByteArray(stride * h)
        for (y in 0 until h) {
            System.arraycopy(good, y * w, padded, y * stride, w)
            for (x in w until stride) padded[y * stride + x] = 0 // padding toàn 0 không được làm sai kết quả
        }
        val r = gate.check(padded, w, h, okPitch, okRoll, rowStride = stride)
        assertTrue(r.passed, "padding không được tính vào, nhận $r")
    }

    @Test
    fun `bao cao chi so do sang hop ly`() {
        val r = gate.check(checkerboard(60, 200), w, h, okPitch, okRoll)
        assertEquals(130.0, r.brightness, 1.0)
        assertTrue(r.contrast > 60)
        assertTrue(r.blurScore > 1000)
    }
}
