package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StepMemoryTest {
    private val sec = 1_000_000_000L
    private val pothole = 5

    /** Ổ gà đi ra khỏi mép dưới khung tại t = 0, d_min_ground = 1.4 m. */
    private fun memoryWithPothole(lStep: Double = 0.3): StepMemory {
        val m = StepMemory(lStep)
        m.observe(listOf(StepCandidate(7, pothole, yMax = 0.97f, dHorizM = 1.5)), -sec / 10, 1.4, 0.0)
        m.observe(emptyList(), 0, 1.4, 0.0)
        assertEquals(1, m.size)
        return m
    }

    @Test
    fun `di cham - tru dan va nhac khi con lai 0_8 m tro xuong`() {
        val m = memoryWithPothole(lStep = 0.3)
        assertTrue(m.reminders(0).isEmpty()) // còn 1.4 m: chưa nhắc
        m.onStep(1 * sec, 0.0) // 1.1
        assertTrue(m.reminders(1 * sec).isEmpty())
        m.onStep(2 * sec, 0.0) // 0.8
        val r = m.reminders(2 * sec)
        assertEquals(1, r.size)
        assertEquals(0.8, r[0].remainingM, 1e-9)
        assertEquals(pothole, r[0].classId)
    }

    @Test
    fun `dung yen - khong het han som`() {
        val m = memoryWithPothole()
        repeat(3) { m.onStep((it + 1) * sec, 0.0) } // còn 0.5 m
        // Đứng chờ 14 s không bước: vẫn nhớ và vẫn nhắc
        assertEquals(1, m.reminders(17 * sec).size)
        // Quá 15 s kể từ bước cuối mới xóa
        assertTrue(m.reminders(19 * sec).isEmpty())
        assertEquals(0, m.size)
    }

    @Test
    fun `buoc qua han thi xoa`() {
        val m = memoryWithPothole(lStep = 0.4)
        // 1.4 -> 1.0 -> 0.6 -> 0.2 -> -0.2 -> -0.6 (xóa)
        repeat(4) { m.onStep((it + 1) * sec, 0.0) }
        assertEquals(1, m.size)
        assertTrue(m.reminders(4 * sec).isEmpty()) // -0.2: đã tới vật, hết nhắc
        m.onStep(5 * sec, 0.0)
        assertEquals(0, m.size)
    }

    @Test
    fun `quay dau qua 45 do thi xoa`() {
        val m = memoryWithPothole()
        m.onStep(1 * sec, 20.0)
        assertEquals(1, m.size)
        m.onStep(2 * sec, 60.0)
        assertEquals(0, m.size)
    }

    @Test
    fun `quay qua moc 360 do van tinh dung goc`() {
        val m = StepMemory(0.3)
        m.observe(listOf(StepCandidate(1, pothole, 0.95f, 1.2)), 0, 1.4, 350.0)
        m.observe(emptyList(), 1, 1.4, 350.0)
        m.onStep(sec, 10.0) // 350° -> 10° chỉ là quay 20°
        assertEquals(1, m.size)
    }

    @Test
    fun `vat bien mat giua khung thi khong nho`() {
        val m = StepMemory(0.3)
        m.observe(listOf(StepCandidate(3, pothole, yMax = 0.6f, dHorizM = 2.5)), 0, 1.4, 0.0)
        m.observe(emptyList(), sec / 10, 1.4, 0.0)
        assertEquals(0, m.size)
    }

    @Test
    fun `vat xuat hien lai thi xoa khoi bo nho`() {
        val m = memoryWithPothole()
        m.observe(listOf(StepCandidate(7, pothole, 0.9f, 1.3)), sec, 1.4, 0.0)
        assertEquals(0, m.size)
    }
}
