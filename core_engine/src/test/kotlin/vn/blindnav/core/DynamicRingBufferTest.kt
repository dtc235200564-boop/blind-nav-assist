package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DynamicRingBufferTest {

    @Test
    fun `bo dem rong tra ve null`() {
        val buf = DynamicRingBuffer<Int>(3)
        assertTrue(buf.isEmpty)
        assertNull(buf.latest())
        assertNull(buf.oldest())
        assertEquals(emptyList(), buf.toList())
    }

    @Test
    fun `them chua day thi giu nguyen thu tu`() {
        val buf = DynamicRingBuffer<Int>(3)
        buf.push(1); buf.push(2)
        assertEquals(listOf(1, 2), buf.toList())
        assertEquals(2, buf.latest())
        assertEquals(1, buf.oldest())
    }

    @Test
    fun `day roi thi day phan tu cu nhat ra`() {
        val buf = DynamicRingBuffer<Int>(3)
        assertNull(buf.push(1)); assertNull(buf.push(2)); assertNull(buf.push(3))
        assertTrue(buf.isFull)
        assertEquals(1, buf.push(4)) // 1 bị đẩy ra
        assertEquals(listOf(2, 3, 4), buf.toList())
    }

    @Test
    fun `them 25 khung vao bo dem 20 thi con dung 20 khung moi nhat`() {
        val buf = DynamicRingBuffer.forMode<Int>(Mode.OUTDOOR_BUSY)
        repeat(25) { buf.push(it) }
        assertEquals(20, buf.size)
        assertEquals((5..24).toList(), buf.toList())
        assertEquals(24, buf.latest())
    }

    @Test
    fun `lastN lay dung cac phan tu moi nhat`() {
        val buf = DynamicRingBuffer<Int>(5)
        (1..7).forEach { buf.push(it) } // còn [3,4,5,6,7]
        assertEquals(listOf(5, 6, 7), buf.lastN(3))
        assertEquals(listOf(3, 4, 5, 6, 7), buf.lastN(10))
        assertEquals(emptyList(), buf.lastN(0))
    }

    @Test
    fun `thu nho giu lai phan tu moi nhat`() {
        val buf = DynamicRingBuffer.forMode<Int>(Mode.OUTDOOR_BUSY) // 20
        repeat(20) { buf.push(it) }
        buf.resizeFor(Mode.INDOOR) // 12
        assertEquals(12, buf.capacity)
        assertEquals((8..19).toList(), buf.toList())
        buf.push(100)
        assertEquals((9..19).toList() + 100, buf.toList())
    }

    @Test
    fun `phong to giu du lieu va them tiep binh thuong`() {
        val buf = DynamicRingBuffer.forMode<Int>(Mode.INDOOR) // 12
        repeat(15) { buf.push(it) } // còn 3..14
        buf.resizeFor(Mode.OUTDOOR) // 16
        assertEquals(16, buf.capacity)
        assertEquals((3..14).toList(), buf.toList())
        repeat(6) { buf.push(100 + it) }
        assertEquals(16, buf.size)
        assertEquals((5..14).toList() + (100..105).toList(), buf.toList())
    }

    @Test
    fun `clear xoa het`() {
        val buf = DynamicRingBuffer<Int>(3)
        buf.push(1); buf.push(2)
        buf.clear()
        assertTrue(buf.isEmpty)
        buf.push(9)
        assertEquals(listOf(9), buf.toList())
    }

    @Test
    fun `get ngoai pham vi bao loi`() {
        val buf = DynamicRingBuffer<Int>(3)
        buf.push(1)
        assertFailsWith<IndexOutOfBoundsException> { buf.get(1) }
        assertFailsWith<IllegalArgumentException> { DynamicRingBuffer<Int>(0) }
    }

    @Test
    fun `ghi va doc dong thoi tu nhieu luong khong loi`() {
        val buf = DynamicRingBuffer<Int>(16)
        val writers = List(4) { w -> Thread { repeat(10_000) { buf.push(w * 100_000 + it) } } }
        val reader = Thread { repeat(10_000) { buf.toList().size.let { s -> check(s in 0..16) } } }
        (writers + reader).forEach { it.start() }
        (writers + reader).forEach { it.join() }
        assertEquals(16, buf.size)
    }
}
