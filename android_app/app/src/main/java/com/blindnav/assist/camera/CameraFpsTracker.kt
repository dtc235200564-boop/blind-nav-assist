package com.blindnav.assist.camera

/**
 * Bộ đo tốc độ khung hình (FPS) thực tế theo cửa sổ trượt dựa trên `elapsedRealtimeNanos`.
 * Tách khỏi Android SDK để có thể kiểm thử đơn vị (Unit Test) trên JVM.
 */
class CameraFpsTracker(
    private val windowSize: Int = 30
) {
    init {
        require(windowSize >= 2) { "windowSize phải >= 2" }
    }

    private val timestampsNs = ArrayDeque<Long>(windowSize + 1)
    private var totalFrameCount: Long = 0L
    private var nonMonotonicCount: Long = 0L
    private var lastTimestampNs: Long = -1L

    /** Ghi nhận một khung hình mới theo mốc `elapsedRealtimeNanos` và trả về FPS hiện tại. */
    @Synchronized
    fun onFrame(timestampNs: Long): Double {
        totalFrameCount++
        if (lastTimestampNs >= 0L && timestampNs <= lastTimestampNs) {
            nonMonotonicCount++
        }
        lastTimestampNs = timestampNs

        timestampsNs.addLast(timestampNs)
        while (timestampsNs.size > windowSize) {
            timestampsNs.removeFirst()
        }

        return currentFps()
    }

    /** Tính FPS trên cửa sổ trượt hiện tại. Trả về 0.0 nếu chưa đủ 2 khung hình. */
    @Synchronized
    fun currentFps(): Double {
        if (timestampsNs.size < 2) return 0.0
        val deltaNs = timestampsNs.last() - timestampsNs.first()
        if (deltaNs <= 0L) return 0.0
        return ((timestampsNs.size - 1).toDouble() * 1_000_000_000.0) / deltaNs.toDouble()
    }

    @Synchronized
    fun totalFrames(): Long = totalFrameCount

    @Synchronized
    fun nonMonotonicTimestamps(): Long = nonMonotonicCount

    @Synchronized
    fun reset() {
        timestampsNs.clear()
        totalFrameCount = 0L
        nonMonotonicCount = 0L
        lastTimestampNs = -1L
    }
}
