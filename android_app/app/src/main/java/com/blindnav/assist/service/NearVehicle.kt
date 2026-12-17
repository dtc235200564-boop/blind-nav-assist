package com.blindnav.assist.service

import vn.blindnav.core.*

internal data class VehicleWarning(val classId: Int, val alert: HazardAlert)

internal class NearVehicle {
    private var lastNs: Long? = null
    private var nextId = 1L

    fun evaluate(boxes: List<RawDetection>, frame: Long, now: Long, intrinsics: Intrinsics,
                 cameraHeight: Double, pitch: Double?): VehicleWarning? {
        if (lastNs?.let { now - it < 1_500_000_000L } == true) return null
        var best: VehicleWarning? = null
        for (box in boxes) {
            if (box.classId !in 1..2 || box.confidence !in 0.40f..1f) continue
            val b = box.bbox.clamped()
            if (!(b.area > 0f)) continue
            val distance = pitch?.let {
                CameraGeometry.groundPoint(b.centerX.toDouble(), b.yMax.toDouble(), cameraHeight, intrinsics, it)
                    ?.takeIf { point -> point.forward > 0 }?.horiz
            }
            val meters = distance ?: Double.POSITIVE_INFINITY
            if (meters > 2.5 && b.height < 0.35f && b.area < 0.12f) continue
            val critical = meters <= 1.5 || b.height >= 0.50f
            val direction = when {
                b.centerX < 0.33f -> Direction.LEFT
                b.centerX > 0.67f -> Direction.RIGHT
                else -> Direction.CENTER
            }
            val alert = HazardAlert(
                alertId = nextId, timestampNs = now, frameId = frame,
                level = if (critical) AlertLevel.CRITICAL else AlertLevel.HIGH,
                hazardType = HazardType.H1_STATIC_OBSTACLE, direction = direction,
                audioClip = AudioClip.STOP,
                hapticPattern = if (critical) HapticPattern.CRITICAL else HapticPattern.HIGH,
                distanceM = distance?.takeIf { it <= 2.5 }
            )
            if (best == null || critical) best = VehicleWarning(box.classId, alert)
            if (critical) break
        }
        if (best != null) {
            lastNs = now
            nextId++
        }
        return best
    }
}
