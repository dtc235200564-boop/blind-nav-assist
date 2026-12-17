package vn.blindnav.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Kalman2DTest {

    private val depthHz = 7.0 // Depth ~7 FPS
    private fun ns(sec: Double) = (sec * 1e9).toLong()

    /** Chạy Kalman với Depth đo được = [measured](t), trả về Kalman sau [seconds] giây. */
    private fun runDepth(seconds: Double, measured: (Double) -> Double): Kalman2D {
        val kf = Kalman2D()
        var t = 0.0
        while (t <= seconds) {
            kf.step(ns(t), u = 0.5, dRaw = measured(t))
            t += 1 / depthHz
        }
        return kf
    }

    @Test
    fun `vat lai gan deu 1_2 m_s thi uoc luong dung toc do va khoang cach`() {
        val rnd = Random(1)
        val kf = runDepth(3.0) { t -> 6.0 - 1.2 * t + rnd.nextDouble(-0.1, 0.1) }
        val trueD = 6.0 - 1.2 * 3.0 // 2.4 m
        assertEquals(-1.2, kf.dDot, 0.2)
        assertEquals(trueD, kf.d, 0.2)
    }

    @Test
    fun `TTC tinh dung bang khoang cach chia toc do`() {
        val kf = runDepth(3.0) { t -> 6.0 - 1.2 * t }
        val ttc = assertNotNull(kf.ttc())
        assertEquals(2.4 / 1.2, ttc, 0.3) // ~2 s
    }

    @Test
    fun `vat dung yen co nhieu thi khong tinh TTC`() {
        val rnd = Random(2)
        val kf = runDepth(5.0) { 3.0 + rnd.nextDouble(-0.15, 0.15) }
        assertTrue(abs(kf.dDot) < 0.15, "vận tốc phải gần 0, nhận ${kf.dDot}")
        assertNull(kf.ttc())
        assertEquals(3.0, kf.d, 0.15)
    }

    @Test
    fun `vat ra xa thi khong tinh TTC`() {
        val kf = runDepth(3.0) { t -> 2.0 + 1.0 * t }
        assertTrue(kf.dDot > 0.5)
        assertNull(kf.ttc())
    }

    @Test
    fun `loc nhip buoc chan giam dao dong it nhat mot nua`() {
        val amp = 0.3
        val stepHz = 1.8
        val lpf = GaitLowPass(1.5)
        val dt = 1 / depthHz
        var maxOut = 0.0
        var t = 0.0
        while (t < 10.0) {
            val y = lpf.filter(3.0 + amp * sin(2 * PI * stepHz * t), dt)
            if (t > 3.0) maxOut = maxOf(maxOut, abs(y - 3.0)) // bỏ giai đoạn khởi động
            t += dt
        }
        assertTrue(maxOut < amp * 0.5, "dao động sau lọc ${"%.3f".format(maxOut)} m, trước lọc $amp m")
    }

    @Test
    fun `vat dung yen nhung nguoi di buoc nhun thi khong bao TTC gia`() {
        val kf = Kalman2D()
        val ass = CollisionAssessor()
        var t = 0.0
        var warned = false
        while (t < 10.0) {
            kf.step(ns(t), u = 0.5, dRaw = 3.0 + 0.3 * sin(2 * PI * 1.8 * t))
            if (ass.assess(3.0, kf.ttc()) != CollisionLevel.NONE && t > 1.0) warned = true
            t += 1 / depthHz
        }
        assertTrue(!warned, "không được báo khi vật đứng yên")
    }

    @Test
    fun `do tre cua bo loc buoc chan duoc bao ra de cong vao ngan sach`() {
        val delay = Kalman2D().filterDelaySeconds
        assertEquals(0.21, delay, 0.01)
    }

    @Test
    fun `du doan khoang cach giua hai lan co Depth`() {
        val kf = runDepth(2.0) { t -> 6.0 - 1.0 * t }
        val before = kf.d
        kf.step(ns(2.0 + 1 / depthHz + 0.3), u = 0.5) // chỉ có YOLO, không có Depth
        assertTrue(kf.d < before, "phải dự đoán vật tiếp tục lại gần")
    }

    @Test
    fun `theo doi vi tri ngang u`() {
        val kf = Kalman2D()
        var t = 0.0
        while (t <= 2.0) {
            kf.step(ns(t), u = 0.2 + 0.1 * t) // vật dịch sang phải 0.1/s
            t += 0.05
        }
        assertEquals(0.4, kf.u, 0.03)
        assertEquals(0.1, kf.uDot, 0.05)
    }
}

class CollisionAssessorTest {

    @Test
    fun `rat gan thi CRITICAL ngay khong cho xac nhan`() {
        val a = CollisionAssessor()
        assertEquals(CollisionLevel.PROXIMITY_CRITICAL, a.assess(dRaw = 1.1, ttc = null))
    }

    @Test
    fun `TTC phai dung 3 khung lien tiep moi bao`() {
        val a = CollisionAssessor()
        assertEquals(CollisionLevel.NONE, a.assess(2.5, ttc = 2.0))
        assertEquals(CollisionLevel.NONE, a.assess(2.4, ttc = 1.9))
        assertEquals(CollisionLevel.TTC_WARNING, a.assess(2.3, ttc = 1.8))
    }

    @Test
    fun `mot khung loi chen giua thi dem lai tu dau`() {
        val a = CollisionAssessor()
        a.assess(2.5, 2.0)
        a.assess(2.4, 1.9)
        assertEquals(CollisionLevel.NONE, a.assess(2.4, null)) // khung lỗi
        assertEquals(CollisionLevel.NONE, a.assess(2.3, 1.8))
        assertEquals(CollisionLevel.NONE, a.assess(2.2, 1.7))
        assertEquals(CollisionLevel.TTC_WARNING, a.assess(2.1, 1.6))
    }

    @Test
    fun `TTC lon hon 2_5 giay thi khong bao`() {
        val a = CollisionAssessor()
        repeat(5) { assertEquals(CollisionLevel.NONE, a.assess(4.0, 3.0)) }
    }

    @Test
    fun `vat ngoai hanh lang di thi khong bao TTC`() {
        val a = CollisionAssessor()
        repeat(5) { assertEquals(CollisionLevel.NONE, a.assess(2.0, 1.5, inCorridor = false)) }
    }
}
