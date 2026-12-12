package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Mô phỏng pipeline bằng đồng hồ giả (không cần chờ thật):
 * camera 30 FPS, YOLO ~20 FPS, Depth ~6.7 FPS, Watchdog tick mỗi 10 ms.
 * Có thể "cắt" từng luồng để kiểm tra Watchdog phản ứng đúng.
 */
class ModeAwareWatchdogTest {

    private class Sim(mode: Mode = Mode.NORMAL) {
        var nowMs = 0L
        val wd = ModeAwareWatchdog(startNs = 0, mode = mode)
        var camera = true
        var yolo = true
        var depth = true
        var qualityOk = true
        val emits = mutableListOf<Long>() // thời điểm (ms) phát FAIL_SAFE
        var last: WatchdogStatus? = null

        /** Chạy thêm [ms] mili-giây. */
        fun run(ms: Long) {
            val end = nowMs + ms
            while (nowMs < end) {
                nowMs += 10
                val ns = nowMs * 1_000_000
                if (camera && nowMs % 30 == 0L) {
                    wd.onFrame(ns)
                    wd.onQuality(qualityOk, ns)
                }
                if (yolo && nowMs % 50 == 0L) wd.onDetection(ns)
                if (depth && nowMs % 150 == 0L) wd.onDepth(ns)
                val s = wd.tick(ns)
                if (s.emitFailSafe) emits += nowMs
                last = s
            }
        }

        val state get() = last!!.state
        val faults get() = last!!.faults
    }

    @Test
    fun `moi luong deu chay thi NORMAL va khong bao`() {
        val sim = Sim()
        sim.run(5_000)
        assertEquals(WatchdogState.NORMAL, sim.state)
        assertTrue(sim.emits.isEmpty())
    }

    @Test
    fun `cat luong Depth thi FAIL_SAFE sau T_STALE 450 ms`() {
        val sim = Sim()
        sim.run(1_050) // Depth cuối lúc 1050
        sim.depth = false
        sim.run(450)
        assertEquals(WatchdogState.NORMAL, sim.state, "đúng 450 ms chưa được coi là cũ")
        sim.run(20)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
        assertTrue(Fault.STALE_DEPTH in sim.faults)
        assertEquals("STALE", sim.last!!.faultReason)
        val latency = sim.emits.first() - 1_050
        assertTrue(latency <= 1_500, "cảnh báo phải đến trong T_ALERT_MAX, thực tế $latency ms")
    }

    @Test
    fun `cat luong YOLO thi FAIL_SAFE`() {
        val sim = Sim()
        sim.run(1_000)
        sim.yolo = false
        sim.run(600)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
        assertTrue(Fault.STALE_DETECTION in sim.faults)
        assertEquals(1, sim.emits.size)
    }

    @Test
    fun `camera dung qua 500 ms thi STALL`() {
        val sim = Sim()
        sim.run(990) // khung cuối lúc 990
        sim.camera = false
        sim.yolo = false
        sim.depth = false
        sim.run(470) // 460 ms sau khung cuối: YOLO/Depth đã cũ nhưng camera chưa tới 500
        assertFalse(Fault.STALL in sim.faults)
        sim.run(60)
        assertTrue(Fault.STALL in sim.faults)
        assertEquals("STALL", sim.last!!.faultReason)
    }

    @Test
    fun `che lens thoang qua chi DEGRADED khong bao`() {
        val sim = Sim()
        sim.run(1_000)
        sim.qualityOk = false
        sim.run(500)
        assertEquals(WatchdogState.DEGRADED, sim.state)
        sim.qualityOk = true
        sim.run(100)
        assertEquals(WatchdogState.NORMAL, sim.state)
        assertTrue(sim.emits.isEmpty())
    }

    @Test
    fun `che lens keo dai 1 giay thi FAIL_SAFE`() {
        val sim = Sim()
        sim.run(990)
        sim.qualityOk = false
        sim.run(1_100)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
        assertEquals("QUALITY_REJECT", sim.last!!.faultReason)
        val first = assertNotNull(sim.emits.firstOrNull())
        assertTrue(first - 990 in 1_000..1_100, "phát sau ~T_DEBOUNCE, thực tế ${first - 990} ms")
    }

    @Test
    fun `dang FAIL_SAFE thi nhac lai moi 1 giay ruoi`() {
        val sim = Sim()
        sim.run(1_000)
        sim.depth = false
        sim.run(5_000)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
        assertTrue(sim.emits.size in 3..5, "nhắc lại định kỳ, không phải mỗi tick: ${sim.emits}")
        sim.emits.zipWithNext().forEach { (a, b) -> assertEquals(1_500, b - a) }
    }

    @Test
    fun `het loi thi RECOVER roi 2 giay sau ve NORMAL`() {
        val sim = Sim()
        sim.run(1_000)
        sim.depth = false
        sim.run(1_000)
        sim.depth = true
        sim.run(160) // có Depth mới
        assertEquals(WatchdogState.RECOVER, sim.state)
        sim.run(1_800)
        assertEquals(WatchdogState.RECOVER, sim.state, "chưa đủ 2 s")
        sim.run(300)
        assertEquals(WatchdogState.NORMAL, sim.state)
    }

    @Test
    fun `loi lai trong luc RECOVER thi quay ve FAIL_SAFE`() {
        val sim = Sim()
        sim.run(1_000)
        sim.depth = false
        sim.run(1_000)
        sim.depth = true
        sim.run(500)
        assertEquals(WatchdogState.RECOVER, sim.state)
        sim.qualityOk = false // chỉ một lỗi nhẹ cũng không được tha khi đang hồi phục
        sim.run(40)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
    }

    @Test
    fun `chap chon lien tuc khong phat qua 1 lan moi giay`() {
        val sim = Sim()
        sim.run(1_000)
        repeat(6) {
            sim.depth = false; sim.run(500) // lỗi
            sim.depth = true; sim.run(200) // hết lỗi -> RECOVER
        }
        sim.emits.zipWithNext().forEach { (a, b) -> assertTrue(b - a >= 1_000, "hai lần phát quá sát: ${sim.emits}") }
    }

    @Test
    fun `che do MODERATE cho phep Depth thua hon 600 ms`() {
        val sim = Sim(Mode.MODERATE)
        sim.run(1_050)
        sim.depth = false
        sim.run(550)
        assertEquals(WatchdogState.NORMAL, sim.state, "550 ms < 600 ms: chưa cũ")
        sim.run(70)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
    }

    @Test
    fun `doi sang SEVERE khi may nong thi T_STALE thanh 750 ms`() {
        val sim = Sim()
        sim.run(1_050)
        sim.wd.setMode(Mode.SEVERE)
        sim.depth = false
        sim.run(700)
        assertEquals(WatchdogState.NORMAL, sim.state)
        sim.run(70)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
    }

    @Test
    fun `chua co du lieu tu luc khoi dong thi bao loi`() {
        val sim = Sim()
        sim.camera = false; sim.yolo = false; sim.depth = false
        sim.run(600)
        assertEquals(WatchdogState.FAIL_SAFE, sim.state)
        assertEquals(1, sim.emits.size)
    }
}
