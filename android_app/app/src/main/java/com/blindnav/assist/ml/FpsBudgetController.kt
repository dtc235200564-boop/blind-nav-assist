package com.blindnav.assist.ml

import vn.blindnav.core.Mode

/**
 * Ngân sách nhịp chạy (FPS target & khoảng cách tối thiểu giữa 2 lần suy luận) của YOLO và Depth
 * theo trạng thái nhiệt [Mode] trong tài liệu Pipeline v4.1:
 * - `NORMAL`:   YOLO 15–20 FPS (target 18 FPS), Depth 5–8 FPS (target 6.5 FPS)
 * - `MODERATE`: YOLO 12–15 FPS (target 13.5 FPS), Depth 3–4 FPS (target 3.5 FPS)
 * - `SEVERE`:   YOLO 10–12 FPS (target 11 FPS), Depth 2–3 FPS (target 2.5 FPS)
 */
data class InferenceBudget(
    val yoloMinIntervalNs: Long,
    val depthMinIntervalNs: Long,
    val yoloTargetFpsRange: String,
    val depthTargetFpsRange: String
)

object FpsBudgetController {

    fun budgetFor(mode: Mode): InferenceBudget = when (mode) {
        Mode.NORMAL -> InferenceBudget(
            yoloMinIntervalNs = 55_000_000L,   // ~18.2 FPS
            depthMinIntervalNs = 150_000_000L, // ~6.7 FPS
            yoloTargetFpsRange = "15–20 FPS",
            depthTargetFpsRange = "5–8 FPS"
        )

        Mode.MODERATE -> InferenceBudget(
            yoloMinIntervalNs = 74_000_000L,   // ~13.5 FPS
            depthMinIntervalNs = 285_000_000L, // ~3.5 FPS
            yoloTargetFpsRange = "12–15 FPS",
            depthTargetFpsRange = "3–4 FPS"
        )

        Mode.SEVERE -> InferenceBudget(
            yoloMinIntervalNs = 90_000_000L,   // ~11.1 FPS
            depthMinIntervalNs = 400_000_000L, // ~2.5 FPS
            yoloTargetFpsRange = "10–12 FPS",
            depthTargetFpsRange = "2–3 FPS"
        )
    }

    /** Kiểm tra xem đã đủ khoảng nghỉ để gửi khung mới sang worker ML hay chưa. */
    fun shouldDispatch(nowNs: Long, lastDispatchNs: Long, minIntervalNs: Long): Boolean {
        return lastDispatchNs < 0L || (nowNs - lastDispatchNs) >= minIntervalNs
    }
}
