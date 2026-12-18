package com.blindnav.assist.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import vn.blindnav.core.AlertLevel
import vn.blindnav.core.Environment
import vn.blindnav.core.FreeSpaceState
import vn.blindnav.core.HazardAlert
import vn.blindnav.core.Mode
import vn.blindnav.core.SpatialObject
import vn.blindnav.core.WatchdogState
import vn.blindnav.core.Zone
import vn.blindnav.core.ZoneStatus
import java.util.Locale

/** Dữ liệu đầu vào vẽ lên [DebugOverlayView] trực tiếp trên `PreviewView`. */
data class DebugOverlayData(
    val trackedObjects: List<SpatialObject> = emptyList(),
    val freeSpace: FreeSpaceState = FreeSpaceState.unknown(),
    val alertClassId: Int? = null,
    val imageAspect: Float = 0.75f,
    val activeAlert: HazardAlert? = null,
    val mode: Mode = Mode.NORMAL,
    val environment: Environment = Environment.OUTDOOR,
    val watchdogState: WatchdogState = WatchdogState.NORMAL,
    val yoloFps: Double = 0.0,
    val depthFps: Double = 0.0,
    val batteryTempC: Float = 0.0f,
    val thermalStatus: String = "NONE",
    val pitchDeg: Double = 0.0,
    val isMockFallback: Boolean = false
)

/**
 * Lớp vẽ đè trực tiếp lên `PreviewView` (TV3 - Final Sprint):
 * - Vẽ Bounding Box + nhãn VN-12 + `trackId` + `d_horiz` (m) của từng [SpatialObject].
 * - Vẽ 3 cột trạng thái hành lang Free-Space (Trái / Giữa / Phải) phía đáy.
 * - Vẽ thanh HUD trạng thái `Mode / Env / YOLO FPS / Depth FPS / Nhiệt / Watchdog` và banner cảnh báo nóng.
 */
class DebugOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    @Volatile
    private var data: DebugOverlayData = DebugOverlayData()

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        isFakeBoldText = true
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        isFakeBoldText = true
    }

    private val zoneTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 23f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val guideLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val rectF = RectF()

    fun update(newData: DebugOverlayData) {
        data = newData
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val snap = data

        // 1. Vẽ thanh HUD trên cùng (Mode / Env / FPS / Nhiệt / Watchdog)
        fillPaint.color = Color.argb(175, 15, 23, 42)
        canvas.drawRect(0f, 0f, w, 68f, fillPaint)
        val hudLine1 = String.format(
            Locale.US,
            "%s | %s | YOLO %.1f | DEPTH %.1f | %.1f°C (%s)",
            snap.mode.name,
            snap.environment.name,
            snap.yoloFps,
            snap.depthFps,
            snap.batteryTempC,
            snap.thermalStatus
        )
        val hudLine2 = String.format(
            Locale.US,
            "WD:%s | Pitch:%+.1f° | %s",
            snap.watchdogState.name,
            snap.pitchDeg,
            if (snap.isMockFallback) "MOCK" else "ON-DEVICE"
        )
        canvas.drawText(hudLine1, 12f, 28f, hudTextPaint)
        canvas.drawText(hudLine2, 12f, 56f, hudTextPaint)

        // 2. Vẽ khung BBox + nhãn + d_horiz (m) cho từng vật thể từ BlindNavCoreEngine
        val imageW = maxOf(w, h * snap.imageAspect)
        val imageH = imageW / snap.imageAspect
        for (obj in snap.trackedObjects) {
            val b = obj.bbox.clamped()
            val left = b.xMin * imageW + (w - imageW) / 2f
            val top = b.yMin * imageH + (h - imageH) / 2f
            val right = b.xMax * imageW + (w - imageW) / 2f
            val bottom = b.yMax * imageH + (h - imageH) / 2f
            rectF.set(left, top, right, bottom)

            val dist = obj.distanceM
            boxPaint.color = when {
                dist != null && dist <= 1.2 -> Color.rgb(239, 68, 68)   // Đỏ: rất gần <= 1.2m
                dist != null && dist <= 2.5 -> Color.rgb(245, 158, 11)  // Cam: cảnh báo gần
                else -> Color.rgb(34, 197, 94)                          // Xanh: an toàn
            }
            canvas.drawRect(rectF, boxPaint)

            val distText = dist?.let { String.format(Locale.US, "%.2fm", it) } ?: "?m"
            val label = "#${obj.trackId ?: "-"} ${obj.className} $distText"
            val textWidth = textPaint.measureText(label)
            val labelTop = (top - 34f).coerceAtLeast(70f)
            fillPaint.color = Color.argb(190, 0, 0, 0)
            canvas.drawRect(left, labelTop, (left + textWidth + 14f).coerceAtMost(w), labelTop + 34f, fillPaint)
            canvas.drawText(label, left + 7f, labelTop + 26f, textPaint)
        }

        // 3. Vẽ vạch chia mờ + 3 ô hành lang Free-Space (Trái / Giữa / Phải) cân đều ở đáy preview
        val barHeight = 52f
        val barTop = h - barHeight
        val zoneW = w / 3f
        val guideTop = if (snap.activeAlert != null) 122f else 72f
        canvas.drawLine(zoneW, guideTop, zoneW, barTop - 4f, guideLinePaint)
        canvas.drawLine(zoneW * 2f, guideTop, zoneW * 2f, barTop - 4f, guideLinePaint)

        val zones = listOf(Zone.LEFT to "TRÁI", Zone.CENTER to "GIỮA", Zone.RIGHT to "PHẢI")
        val fm = zoneTextPaint.fontMetrics
        val baselineOffset = (barHeight - (fm.bottom - fm.top)) / 2f - fm.top
        zones.forEachIndexed { idx, (zone, labelVi) ->
            val zs = snap.freeSpace.zone(zone)
            val x0 = idx * zoneW
            val x1 = (idx + 1) * zoneW
            fillPaint.color = when (zs.status) {
                ZoneStatus.FREE -> Color.argb(175, 22, 163, 74)       // Xanh lá: lối trống
                ZoneStatus.UNKNOWN -> Color.argb(175, 71, 85, 105)    // Xám: chưa đủ dữ liệu Depth
                ZoneStatus.BLOCKED -> {
                    val veryClose = zs.nearestDropoffM != null || (zs.nearestObstacleM ?: Double.POSITIVE_INFINITY) <= 1.2
                    if (veryClose) Color.argb(205, 220, 38, 38)       // Đỏ: rất gần <= 1.2m hoặc hụt chân
                    else Color.argb(185, 217, 119, 6)                 // Cam: có vật cản 1.2–2.5m
                }
            }
            rectF.set(x0 + 4f, barTop + 2f, x1 - 4f, h - 4f)
            canvas.drawRoundRect(rectF, 10f, 10f, fillPaint)
            val distStr = zs.nearestDropoffM?.let { String.format(Locale.US, "HỤT %.1fm", it) }
                ?: zs.nearestObstacleM?.let { String.format(Locale.US, "%.1fm", it) }
                ?: when (zs.status) {
                    ZoneStatus.FREE -> "TRỐNG"
                    ZoneStatus.UNKNOWN -> "CHƯA RÕ"
                    ZoneStatus.BLOCKED -> "CHẶN"
                }
            val centerX = (x0 + x1) / 2f
            canvas.drawText("$labelVi: $distStr", centerX, barTop + baselineOffset, zoneTextPaint)
        }

        // 4. Vẽ banner cảnh báo khẩn cấp nếu có Alert
        val alert = snap.activeAlert
        if (alert != null) {
            val bannerTop = 72f
            fillPaint.color = when (alert.level) {
                AlertLevel.FAIL_SAFE -> Color.argb(225, 153, 27, 27)
                AlertLevel.CRITICAL -> Color.argb(225, 220, 38, 38)
                AlertLevel.HIGH -> Color.argb(215, 217, 119, 6)
            }
            canvas.drawRect(8f, bannerTop, w - 8f, bannerTop + 44f, fillPaint)
            val dStr = alert.distanceM?.let { String.format(Locale.US, " %.2fm", it) } ?: ""
            val detail = when {
                alert.level == AlertLevel.FAIL_SAFE ->
                    "DỪNG! (${alert.faultReason ?: alert.hazardType.name})"
                snap.alertClassId == 0 -> "NGƯỜI GẦN$dStr!"
                snap.alertClassId == 1 -> "XE MÁY GẦN$dStr!"
                snap.alertClassId == 2 -> "Ô TÔ GẦN$dStr!"
                snap.alertClassId == 10 -> "GHẾ GẦN$dStr!"
                snap.alertClassId == 11 -> "BÀN GẦN$dStr!"
                alert.hazardType == vn.blindnav.core.HazardType.H2_DROP_OFF -> "BẬC XUỐNG / Ổ GÀ$dStr!"
                alert.hazardType == vn.blindnav.core.HazardType.H3_HEAD_LEVEL -> "VẬT NGANG ĐẦU$dStr!"
                else -> "${alert.audioClip.name} • VẬT CẢN$dStr!"
            }
            val msg = "${alert.level.name} • $detail"
            canvas.drawText(msg, 18f, bannerTop + 31f, textPaint)
        }
    }
}
