package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlertSchedulerTest {
    private val ms = 1_000_000L

    private fun cand(key: String, level: AlertLevel, score: Double = 1.0, audio: AudioClip = AudioClip.STOP) =
        HazardCandidate(key, level, HazardType.H1_STATIC_OBSTACLE, score, Direction.CENTER, audio, 1.5, null, 1, 10)

    @Test
    fun `nhieu moi nguy cung luc chi phat dung mot cai nguy hiem nhat`() {
        val s = AlertScheduler()
        val list = listOf(cand("a", AlertLevel.CRITICAL, 3.0), cand("b", AlertLevel.CRITICAL, 2.0), cand("c", AlertLevel.HIGH), cand("d", AlertLevel.HIGH), cand("e", AlertLevel.HIGH))
        val a = s.offer(list, 0)
        assertNotNull(a)
        assertEquals(AlertLevel.CRITICAL, a.alert.level)
        assertEquals(1, a.alert.sourceTrackId)
        // Ngay sau đó không phát thêm (minGap), tránh đọc dồn dập 5 cảnh báo
        assertNull(s.offer(list, 100 * ms))
    }

    @Test
    fun `CRITICAL ngat duoc HIGH vua phat`() {
        val s = AlertScheduler()
        val h = s.offer(listOf(cand("a", AlertLevel.HIGH, audio = AudioClip.LEFT)), 0)!!
        assertEquals(HapticPattern.HIGH, h.alert.hapticPattern)
        assertEquals(AudioClip.LEFT, h.alert.audioClip)
        val c = s.offer(listOf(cand("b", AlertLevel.CRITICAL)), 200 * ms)
        assertNotNull(c)
        assertTrue(c.interruptsCurrent)
        assertEquals(HapticPattern.CRITICAL, c.alert.hapticPattern)
    }

    @Test
    fun `HIGH khong ngat duoc CRITICAL`() {
        val s = AlertScheduler()
        s.offer(listOf(cand("a", AlertLevel.CRITICAL)), 0)
        assertNull(s.offer(listOf(cand("b", AlertLevel.HIGH)), 300 * ms))
    }

    @Test
    fun `cung mot moi nguy HIGH khong nhac lai trong cooldown, nang muc thi bao ngay`() {
        val s = AlertScheduler()
        s.offer(listOf(cand("a", AlertLevel.HIGH)), 0)
        assertNull(s.offer(listOf(cand("a", AlertLevel.HIGH)), 1_000 * ms))
        assertNull(s.offer(listOf(cand("a", AlertLevel.HIGH)), 2_900 * ms))
        assertNotNull(s.offer(listOf(cand("a", AlertLevel.HIGH)), 3_100 * ms))
        val up = s.offer(listOf(cand("a", AlertLevel.CRITICAL)), 3_300 * ms)
        assertNotNull(up)
        assertEquals(AlertLevel.CRITICAL, up.alert.level)
    }

    @Test
    fun `moi nguy dang cooldown thi nhuong cho moi nguy khac cung muc`() {
        val s = AlertScheduler()
        s.offer(listOf(cand("a", AlertLevel.HIGH, 5.0)), 0)
        val next = s.offer(listOf(cand("a", AlertLevel.HIGH, 5.0), cand("b", AlertLevel.HIGH, 1.0)), 800 * ms)
        assertNotNull(next)
        assertEquals(10L, next.alert.frameId)
        assertEquals(2L, next.alert.alertId)
    }

    @Test
    fun `CRITICAL con do thi nhac lai sau 1_5 s`() {
        val s = AlertScheduler()
        s.offer(listOf(cand("a", AlertLevel.CRITICAL)), 0)
        assertNull(s.offer(listOf(cand("a", AlertLevel.CRITICAL)), 1_000 * ms))
        assertNotNull(s.offer(listOf(cand("a", AlertLevel.CRITICAL)), 1_600 * ms))
    }

    @Test
    fun `FAIL_SAFE luon phat, rung dai va Dung`() {
        val s = AlertScheduler()
        s.offer(listOf(cand("a", AlertLevel.CRITICAL)), 0)
        val f = s.failSafe(50 * ms, "STALL")
        assertTrue(f.interruptsCurrent)
        assertEquals(AlertLevel.FAIL_SAFE, f.alert.level)
        assertEquals(HapticPattern.FAIL_SAFE, f.alert.hapticPattern)
        assertEquals(AudioClip.STOP, f.alert.audioClip)
        assertEquals("STALL", f.alert.faultReason)
        // Ngay sau FAIL_SAFE, cảnh báo thường không chen ngang
        assertNull(s.offer(listOf(cand("b", AlertLevel.CRITICAL)), 300 * ms))
    }

    @Test
    fun `da bao Dung vi TTC, lot vao vung Proximity thi bao lai ngay`() {
        val s = AlertScheduler()
        s.offer(listOf(cand("a", AlertLevel.CRITICAL).copy(urgency = 1)), 0)
        assertNull(s.offer(listOf(cand("a", AlertLevel.CRITICAL).copy(urgency = 1)), 600 * ms))
        val again = s.offer(listOf(cand("a", AlertLevel.CRITICAL).copy(urgency = 2)), 600 * ms)
        assertNotNull(again)
        assertTrue(again.interruptsCurrent)
    }
}
