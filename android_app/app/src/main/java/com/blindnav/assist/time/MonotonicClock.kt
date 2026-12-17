package com.blindnav.assist.time

import android.os.SystemClock

/**
 * Giao diện nguồn đồng hồ đơn điệu (monotonic clock) dùng chung cho toàn bộ pipeline Android.
 *
 * Yêu cầu kỹ thuật (TV3 - Ngày 1):
 * - Mọi mốc thời gian trong pipeline phải sử dụng [SystemClock.elapsedRealtimeNanos] (đơn vị nanosecond).
 * - Tuyệt đối không dùng giờ đồng hồ hệ thống (System.currentTimeMillis) để tránh nhảy giờ khi đồng bộ NTP.
 * - Tách thành interface để Unit Test trên JVM có thể tiêm đồng hồ giả lập xác định (deterministic).
 */
interface MonotonicClock {
    /** Trả về mốc thời gian đơn điệu tính bằng nanosecond kể từ lúc thiết bị khởi động. */
    fun elapsedRealtimeNanos(): Long
}

/**
 * Triển khai [MonotonicClock] thực tế trên thiết bị Android thông qua [SystemClock.elapsedRealtimeNanos].
 */
class AndroidMonotonicClock : MonotonicClock {
    override fun elapsedRealtimeNanos(): Long = SystemClock.elapsedRealtimeNanos()
}
