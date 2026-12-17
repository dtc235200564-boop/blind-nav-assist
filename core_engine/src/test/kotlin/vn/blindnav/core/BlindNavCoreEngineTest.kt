package vn.blindnav.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Kiểm thử đầu-cuối: mô phỏng người đi bộ 1.2 m/s về phía một vật cản, YOLO 15 FPS, Depth 7.5 FPS trễ 2 khung.
 */
class BlindNavCoreEngineTest {
    private val frameNs = 66_666_667L // 15 FPS
    private val ms = 1_000_000L
    private val hUser = 1.70f
    private val reg = TestFiles.registry

    private val goodLuma: ByteArray = Random(7).let { r -> ByteArray(48 * 64) { (60 + r.nextInt(140)).toByte() } }
    private val coveredLuma = ByteArray(48 * 64) { 20 }

    private fun newEngine(env: Environment = Environment.OUTDOOR) =
        BlindNavCoreEngine(CalibrationConfig.SAMPLE, reg, hCamM = 0.74f * hUser, lStepM = 0.415f * hUser, initialEnvironment = env)

    private class Event(val frame: Long, val trueDistance: Double, val out: EngineOutput)

    /** Chạy kịch bản đi thẳng vào vật [classId] bắt đầu từ [startM]. */
    private fun walkTowards(engine: BlindNavCoreEngine, classId: Int, startM: Double, speed: Double = 1.2, frames: Int = 60): List<Event> {
        val scene = SyntheticScene(hCamM = 0.74 * hUser)
        val events = ArrayList<Event>()
        val depthQueue = ArrayDeque<Triple<Long, Long, DepthMap>>()
        for (k in 0L until frames) {
            val t = k * frameNs
            val d = startM - speed * t / 1e9
            if (d < 0.5) break
            val box = SyntheticScene.Box(d, -0.3, 0.3, 0.0, 1.0)
            scene.boxes.clear()
            scene.boxes += box
            engine.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            val b = scene.bboxOf(box).clamped()
            val out = engine.onDetections(k, t, listOf(RawDetection(classId, 0.9f, b.xMin, b.yMin, b.xMax, b.yMax)))
            events += Event(k, d, out)
            if (k % 2 == 0L) depthQueue.addLast(Triple(k, t, scene.render(96, 128)))
            // Kết quả Depth của khung k-2 về tới lúc khung k (trễ ~133 ms)
            while (depthQueue.isNotEmpty() && depthQueue.first().first <= k - 2) {
                val (fid, ts, map) = depthQueue.removeFirst()
                val dOut = engine.onDepthMap(fid, ts, map.values, map.width, map.height, 95)
                events += Event(k, d, dOut)
            }
            engine.onWatchdogTick(t)?.let { error("Không được FAIL_SAFE khi mọi thứ bình thường: $it") }
        }
        return events
    }

    @Test
    fun `di vao vat can - bao HIGH huong ne truoc roi CRITICAL Dung, khong im lang`() {
        val events = walkTowards(newEngine(), classId = 3, startM = 5.0)
        val alerts = events.mapNotNull { e -> e.out.alert?.let { e to it } }
        assertTrue(alerts.isNotEmpty(), "phải có cảnh báo")
        val firstHigh = alerts.firstOrNull { it.second.level == AlertLevel.HIGH }
        val firstCritical = alerts.firstOrNull { it.second.level == AlertLevel.CRITICAL }
        assertNotNull(firstHigh, "phải có HIGH khi TTC ≤ 2.5 s")
        assertNotNull(firstCritical, "phải có CRITICAL khi tới gần")
        assertTrue(alerts.indexOf(firstHigh) < alerts.indexOf(firstCritical), "HIGH phải đến trước CRITICAL")
        assertTrue(firstHigh.second.audioClip in setOf(AudioClip.LEFT, AudioClip.RIGHT), "HIGH với cột điện giữa đường phải chỉ hướng né")
        assertEquals(AudioClip.STOP, firstCritical.second.audioClip)
        assertEquals(HazardType.H1_STATIC_OBSTACLE, firstCritical.second.hazardType)
        // CRITICAL phải bật khi còn cách vật > 1.0 m (Proximity 1.2 m, chưa quá muộn)
        assertTrue(firstCritical.first.trueDistance > 1.0, "CRITICAL quá muộn: ${firstCritical.first.trueDistance} m")
        // Vẫn đi tiếp sau "Dừng!" thì khi vào vùng ≤ 1.2 m phải được nhắc lại
        assertTrue(alerts.any { it.second.level == AlertLevel.CRITICAL && it.first.trueDistance <= 1.3 && it !== firstCritical }, "phải nhắc lại khi vào vùng Proximity")
        // Không đọc dồn dập: hai cảnh báo liên tiếp cách nhau ≥ 700 ms trừ khi mức cao hơn ngắt mức thấp
        alerts.zipWithNext().forEach { (a, b) ->
            val gap = b.second.timestampNs - a.second.timestampNs
            assertTrue(gap >= 700 * ms || b.second.level.rank > a.second.level.rank, "hai cảnh báo quá sát nhau: $gap ns")
        }
    }

    @Test
    fun `khoang cach theo doi khop thuc te`() {
        val events = walkTowards(newEngine(), classId = 3, startM = 5.0, frames = 30)
        val last = events.last { it.out.trackedObjects.isNotEmpty() && it.out.trackedObjects[0].motion != null }
        val obj = last.out.trackedObjects.single()
        assertEquals(last.trueDistance, obj.motion!!.d, 0.35)
        assertTrue(obj.motion!!.dDot < -0.6, "phải thấy đang lại gần, dDot = ${obj.motion!!.dDot}")
        assertNotNull(obj.depth)
        assertEquals("electric_pole", obj.className)
        assertTrue(obj.toJson().contains("\"track_id\":"))
    }

    @Test
    fun `cat Depth thi FAIL_SAFE STALE trong T_STALE`() {
        val e = newEngine()
        walkTowards(e, 3, 6.0, speed = 0.0, frames = 10) // đứng yên, mọi thứ bình thường
        val t0 = 9 * frameNs
        var alert: HazardAlert? = null
        var k = 10L
        while (alert == null && k < 40) {
            val t = k * frameNs
            e.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            e.onDetections(k, t, emptyList())
            alert = e.onWatchdogTick(t) // không còn onDepthMap
            k++
        }
        assertNotNull(alert)
        assertEquals(AlertLevel.FAIL_SAFE, alert.level)
        assertEquals("STALE", alert.faultReason)
        assertEquals(HapticPattern.FAIL_SAFE, alert.hapticPattern)
        // Depth cuối cùng chụp ở khung 6 (t ≈ 400 ms): FAIL_SAFE phải tới trong ≤ T_STALE + 1 khung sau đó
        assertTrue(alert.timestampNs - 6 * frameNs <= 450 * ms + frameNs, "FAIL_SAFE trễ: ${(alert.timestampNs - t0) / ms} ms")
        assertEquals(WatchdogState.FAIL_SAFE, e.watchdogState)
    }

    @Test
    fun `cat YOLO thi FAIL_SAFE`() {
        val e = newEngine()
        walkTowards(e, 3, 6.0, speed = 0.0, frames = 10)
        val map = SyntheticScene().render(96, 128)
        var alert: HazardAlert? = null
        var k = 10L
        while (alert == null && k < 40) {
            val t = k * frameNs
            e.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            e.onDepthMap(k, t, map.values, map.width, map.height, 90) // Depth vẫn chạy, YOLO thì không
            alert = e.onWatchdogTick(t)
            k++
        }
        assertNotNull(alert)
        assertEquals("STALE", alert.faultReason)
    }

    @Test
    fun `che ong kinh qua 1 giay thi FAIL_SAFE QUALITY_REJECT`() {
        val e = newEngine()
        walkTowards(e, 3, 6.0, speed = 0.0, frames = 10)
        val map = SyntheticScene().render(96, 128)
        var alert: HazardAlert? = null
        var firstCoveredNs = -1L
        var k = 10L
        while (alert == null && k < 60) {
            val t = k * frameNs
            val q = e.onCameraFrame(k, t, coveredLuma, 48, 64, 10f, 0f)
            if (firstCoveredNs < 0) {
                firstCoveredNs = t
                assertEquals(RejectReason.LENS_COVERED, q.reason)
            }
            e.onDetections(k, t, emptyList())
            e.onDepthMap(k, t, map.values, map.width, map.height, 90)
            alert = e.onWatchdogTick(t)
            k++
        }
        assertNotNull(alert)
        assertEquals("QUALITY_REJECT", alert.faultReason)
        val delay = alert.timestampNs - firstCoveredNs
        assertTrue(delay in 1_000 * ms..1_500 * ms, "che lens -> FAIL_SAFE sau ${delay / ms} ms, yêu cầu ≤ 1.5 s")
    }

    @Test
    fun `che do nhiet SEVERE noi rong T_STALE len 750 ms`() {
        val e = newEngine()
        e.onThermalModeChanged(Mode.SEVERE)
        walkTowards(e, 3, 6.0, speed = 0.0, frames = 10)
        // Depth cuối ở khung 6 (~400 ms). 600 ms sau vẫn chưa được FAIL_SAFE ở SEVERE
        val tLastDepth = 6 * frameNs
        for (k in 10L..15L) {
            val t = k * frameNs
            e.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            e.onDetections(k, t, emptyList())
            if (t - tLastDepth < 700 * ms) assertNull(e.onWatchdogTick(t), "SEVERE: chưa tới 750 ms thì chưa FAIL_SAFE")
        }
        assertNotNull(e.onWatchdogTick(tLastDepth + 800 * ms))
    }

    @Test
    fun `doi moi truong trong nha dung he so affine khac`() {
        val outdoor = walkTowards(newEngine(Environment.OUTDOOR), 3, 3.0, speed = 0.0, frames = 12)
        val engine = newEngine(Environment.OUTDOOR)
        walkTowards(engine, 3, 3.0, speed = 0.0, frames = 2)
        engine.onEnvironmentChanged(Environment.INDOOR)
        assertEquals(Environment.INDOOR, engine.environment)
        // Cùng bản đồ D_raw (sinh theo hệ số OUTDOOR) nhưng đọc bằng hệ số INDOOR -> ra khoảng cách khác
        val indoorOut = walkTowards(engine, 3, 3.0, speed = 0.0, frames = 12)
        val dOut = outdoor.last { it.out.trackedObjects.firstOrNull()?.depth != null }.out.trackedObjects[0].depth!!.dHorizM
        val dIn = indoorOut.last { it.out.trackedObjects.firstOrNull()?.depth != null }.out.trackedObjects[0].depth!!.dHorizM
        assertTrue(dIn < dOut - 0.1, "INDOOR ($dIn) phải khác OUTDOOR ($dOut)")
    }

    @Test
    fun `o ga ra khoi mep duoi roi buoc toi thi nhac H2`() {
        val e = newEngine()
        // Ổ gà thấy ở sát mép dưới vài khung rồi biến mất (đã vào vùng mù dưới chân)
        for (k in 0L until 4L) {
            val t = k * frameNs
            e.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            e.onDetections(k, t, listOf(RawDetection(5, 0.8f, 0.4f, 0.85f, 0.6f, 0.99f)))
        }
        var reminder: HazardAlert? = null
        var k = 4L
        while (reminder == null && k < 60) {
            val t = k * frameNs
            e.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            if (k % 8 == 0L) e.onStepDetected(t, 0f) // ~2 bước/giây
            reminder = e.onDetections(k, t, emptyList()).alert
            k++
        }
        assertNotNull(reminder)
        assertEquals(HazardType.H2_DROP_OFF, reminder.hazardType)
        assertTrue(reminder.distanceM!! <= 0.8)
    }

    @Test
    fun `5 vat cung luc chi phat mot canh bao`() {
        val e = newEngine()
        val scene = SyntheticScene(hCamM = 0.74 * hUser)
        // 5 vật xếp hàng ngang ở 1.1 m: hành lang giữa có vật -> CRITICAL, nhưng chỉ một cảnh báo
        val boxes = (0 until 5).map { i -> SyntheticScene.Box(1.1, -1.0 + i * 0.45, -0.7 + i * 0.45, 0.0, 1.0) }
        scene.boxes += boxes
        val map = scene.render(96, 128)
        val dets = boxes.mapIndexed { i, b -> scene.bboxOf(b).clamped().let { RawDetection(listOf(0, 1, 2, 10, 11)[i], 0.9f, it.xMin, it.yMin, it.xMax, it.yMax) } }
        val alerts = ArrayList<HazardAlert>()
        for (k in 0L until 6L) {
            val t = k * frameNs
            e.onCameraFrame(k, t, goodLuma, 48, 64, 10f, 0f)
            e.onDetections(k, t, dets).alert?.let(alerts::add)
            e.onDepthMap(k, t, map.values, map.width, map.height, 90).alert?.let(alerts::add)
        }
        assertEquals(1, alerts.size, "trong 400 ms chỉ được phát 1 cảnh báo, thực tế: $alerts")
        assertEquals(AlertLevel.CRITICAL, alerts[0].level)
    }
}
