package vn.blindnav.core

/**
 * Bộ đệm vòng: chỉ giữ N phần tử MỚI NHẤT. Khi đầy, thêm phần tử mới sẽ đè lên phần tử cũ nhất.
 *
 * Ví dụ với capacity = 3:
 *   push(A) push(B) push(C)  -> [A, B, C]
 *   push(D)                  -> [B, C, D]   (A bị đẩy ra)
 *
 * "Dynamic" = có thể đổi kích thước lúc đang chạy ([resize]) khi đổi chế độ (12 / 16 / 20 khung),
 * vẫn giữ lại các phần tử mới nhất.
 *
 * An toàn đa luồng: camera thread ghi, engine thread đọc -> mọi hàm đều @Synchronized.
 */
class DynamicRingBuffer<T>(capacity: Int) {

    init {
        require(capacity > 0) { "capacity phải > 0, nhận được $capacity" }
    }

    private var items: Array<Any?> = arrayOfNulls(capacity)
    private var head = 0 // vị trí sẽ ghi phần tử tiếp theo
    private var count = 0 // số phần tử đang có

    /** Sức chứa hiện tại. */
    val capacity: Int
        @Synchronized get() = items.size

    /** Số phần tử đang có (luôn <= capacity). */
    val size: Int
        @Synchronized get() = count

    val isEmpty: Boolean
        @Synchronized get() = count == 0

    val isFull: Boolean
        @Synchronized get() = count == items.size

    /**
     * Thêm phần tử mới. Trả về phần tử cũ nhất bị đẩy ra (nếu bộ đệm đã đầy), ngược lại null.
     */
    @Synchronized
    fun push(item: T): T? {
        @Suppress("UNCHECKED_CAST")
        val evicted = if (count == items.size) items[head] as T else null
        items[head] = item
        head = (head + 1) % items.size
        if (count < items.size) count++
        return evicted
    }

    /** Phần tử mới nhất, hoặc null nếu rỗng. */
    @Synchronized
    fun latest(): T? = if (count == 0) null else get(count - 1)

    /** Phần tử cũ nhất, hoặc null nếu rỗng. */
    @Synchronized
    fun oldest(): T? = if (count == 0) null else get(0)

    /**
     * Lấy phần tử theo thứ tự thời gian: index 0 = cũ nhất, index size-1 = mới nhất.
     */
    @Synchronized
    fun get(index: Int): T {
        if (index !in 0 until count) throw IndexOutOfBoundsException("index $index, size $count")
        val start = (head - count + items.size) % items.size
        @Suppress("UNCHECKED_CAST")
        return items[(start + index) % items.size] as T
    }

    /** Bản sao danh sách, từ cũ nhất đến mới nhất. */
    @Synchronized
    fun toList(): List<T> = List(count) { get(it) }

    /** N phần tử mới nhất (hoặc ít hơn nếu chưa đủ), từ cũ đến mới. */
    @Synchronized
    fun lastN(n: Int): List<T> {
        require(n >= 0) { "n phải >= 0" }
        val k = minOf(n, count)
        return List(k) { get(count - k + it) }
    }

    /**
     * Đổi sức chứa, giữ lại các phần tử MỚI NHẤT.
     * Thu nhỏ từ 20 xuống 12 khi đang có 20 phần tử -> giữ 12 cái mới nhất.
     */
    @Synchronized
    fun resize(newCapacity: Int) {
        require(newCapacity > 0) { "newCapacity phải > 0, nhận được $newCapacity" }
        if (newCapacity == items.size) return
        val kept = lastN(newCapacity)
        items = arrayOfNulls(newCapacity)
        kept.forEachIndexed { i, v -> items[i] = v }
        count = kept.size
        head = count % newCapacity
    }

    /** Đổi kích thước theo chế độ (INDOOR=12, OUTDOOR=16, OUTDOOR_BUSY=20). */
    fun resizeFor(mode: Mode) = resize(mode.ringBufferSize)

    @Synchronized
    fun clear() {
        items.fill(null)
        head = 0
        count = 0
    }

    companion object {
        fun <T> forMode(mode: Mode) = DynamicRingBuffer<T>(mode.ringBufferSize)
    }
}
