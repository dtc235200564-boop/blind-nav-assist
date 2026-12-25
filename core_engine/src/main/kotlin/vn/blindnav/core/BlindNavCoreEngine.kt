package vn.blindnav.core

/**
 * Cấu hình toàn bộ core_engine. Mặc định = các số trong tài liệu Pipeline; chỉ đổi khi chỉnh ngưỡng bằng clip thật.
 *
 * @param risk  null = tự tính lateralPerU từ intrinsics của CalibrationConfig
 * @param depthMatchToleranceMs  ghép Depth với khung YOLO lệch thời điểm tối đa bấy nhiêu (khi không trùng frame_id)
 */
data class EngineConfig(
    val quality: QualityGateConfig = QualityGateConfig(),
    val watchdog: WatchdogConfig = WatchdogConfig(),
    val byteTrack: ByteTrackConfig = ByteTrackConfig(),
    val kalman: Kalman2DConfig = Kalman2DConfig(),
    val fusion: SpatialFusionConfig = SpatialFusionConfig(),
    val freeSpace: FreeSpaceConfig = FreeSpaceConfig(),
    val stepMemory: StepMemoryConfig = StepMemoryConfig(),
    val risk: RiskConfig? = null,
    val scheduler: SchedulerConfig = SchedulerConfig(),
    val depthMatchToleranceMs: Long = 100,
)

/**
 * Kết quả mỗi lần gọi [BlindNavCoreEngine.onDetections] / [BlindNavCoreEngine.onDepthMap].
 *
 * @param alert             cảnh báo cần phát NGAY (null = không phát gì)
 * @param interruptCurrent  true = ngắt clip / rung đang phát để phát [alert]
 * @param trackedObjects    các vật đang theo dõi (cho Debug Overlay và CSV)
 * @param freeSpace         lối trống Trái/Giữa/Phải (FreeSpaceState.unknown() khi Depth chưa có hoặc đã cũ)
 */
data class EngineOutput(
    val alert: HazardAlert?,
    val interruptCurrent: Boolean,
    val trackedObjects: List<SpatialObject>,
    val freeSpace: FreeSpaceState,
    val watchdogState: WatchdogState,
)

/**
 * ĐIỂM GỌI DUY NHẤT của core_engine cho app Android (TV3). Gom: QualityGate, DynamicRingBuffer, ByteTrack,
 * SpatialFusion, Kalman2D, FreeSpaceAnalyzer, StepMemory, RiskScorer, AlertScheduler, ModeAwareWatchdog.
 *
 * Mọi thời điểm là `SystemClock.elapsedRealtimeNanos()` LÚC CHỤP khung hình. Các hàm đều an toàn đa luồng
 * (luồng YOLO và luồng Depth gọi song song được).
 *
 * ```
 * val engine = BlindNavCoreEngine(CalibrationConfig.fromJson(calibJson), ClassRegistry.fromYaml(classesYaml),
 *                                 hCamM = 0.74f * hUser, lStepM = 0.415f * hUser)
 * camera:   val q = engine.onCameraFrame(id, ts, yPlane, w, h, pitch, roll)   // q.passed = false -> bỏ khung
 * YOLO:     handle(engine.onDetections(id, ts, boxes))
 * Depth:    handle(engine.onDepthMap(id, ts, depth, dw, dh, inferMs))
 * mỗi ~100 ms: engine.onWatchdogTick(now)?.let(::play)
 * bước chân: engine.onStepDetected(ts, yaw)
 * nhiệt / môi trường: engine.onThermalModeChanged(mode); engine.onEnvironmentChanged(env)
 * ```
 */
class BlindNavCoreEngine(
    private val calibration: CalibrationConfig,
    private val classRegistry: ClassRegistry,
    private val hCamM: Float,
    private val lStepM: Float,
    private val config: EngineConfig = EngineConfig(),
    initialMode: Mode = Mode.NORMAL,
    initialEnvironment: Environment = Environment.OUTDOOR,
) {
    init {
        require(hCamM > 0f && lStepM > 0f) { "hCamM và lStepM phải > 0 (lấy từ chiều cao người dùng)" }
    }

    private class FrameMeta(val frameId: Long, val tsNs: Long, val pitchDeg: Double)
    private class DetectionRecord(val frameId: Long, val tsNs: Long, val tracks: List<Track>)
    private class LatestDepth(val frameId: Long, val tsNs: Long, val map: DepthMap, val pitchDeg: Double)
    private class Measured(val distance: ObjectDistance, val tsNs: Long)

    var mode: Mode = initialMode
        private set
    var environment: Environment = initialEnvironment
        private set

    /** Độ trễ suy luận Depth gần nhất (ms), để TV3 ghi CSV. */
    var lastDepthInferMs: Long = 0
        private set

    private val qualityGate = QualityGate(config.quality)
    private var watchdog: ModeAwareWatchdog? = null
    private val tracker = ByteTrack(config.byteTrack)
    private val fusion = SpatialFusion(calibration, config.fusion)
    private val freeSpaceAnalyzer = FreeSpaceAnalyzer(calibration, config.freeSpace)
    private val stepMemory = StepMemory(lStepM.toDouble(), config.stepMemory)
    private val risk = RiskScorer(
        classRegistry,
        config.risk ?: RiskConfig(lateralPerU = calibration.intrinsics.width / calibration.intrinsics.fx),
    )
    private val scheduler = AlertScheduler(config.scheduler)

    private val frames = DynamicRingBuffer.forMode<FrameMeta>(initialMode)
    private val detections = DynamicRingBuffer.forMode<DetectionRecord>(initialMode)
    private val kalmans = HashMap<Int, Kalman2D>()
    private val kalmanLastNs = HashMap<Int, Long>()
    private val measured = HashMap<Int, Measured>()
    private var latestDepth: LatestDepth? = null
    private var latestFreeSpace: FreeSpaceState? = null
    private var lastPitchDeg = 10.0
    private var lastYawDeg: Double? = null
    private var nowNs = Long.MIN_VALUE

    val watchdogState: WatchdogState @Synchronized get() = watchdog?.state ?: WatchdogState.NORMAL

    @Synchronized
    fun onThermalModeChanged(mode: Mode) {
        this.mode = mode
        frames.resizeFor(mode)
        detections.resizeFor(mode)
        watchdog?.setMode(mode)
    }

    @Synchronized
    fun onEnvironmentChanged(env: Environment) {
        environment = env
    }

    @Synchronized
    fun onStepDetected(timestampNs: Long, yawDeg: Float) {
        advance(timestampNs)
        lastYawDeg = yawDeg.toDouble()
        stepMemory.onStep(timestampNs, yawDeg.toDouble())
    }

    /**
     * Mỗi khung camera. [yPlane] là kênh Y (độ sáng) của YUV_420_888.
     * @param rowStride số byte mỗi hàng của yPlane (CameraX có thể > w); mặc định = w
     */
    @JvmOverloads
    @Synchronized
    fun onCameraFrame(
        frameId: Long,
        tsNs: Long,
        yPlane: ByteArray,
        w: Int,
        h: Int,
        pitchDeg: Float,
        rollDeg: Float,
        rowStride: Int = w,
    ): QualityResult {
        advance(tsNs)
        val q = qualityGate.check(yPlane, w, h, pitchDeg.toDouble(), rollDeg.toDouble(), rowStride)
        val wd = wd(tsNs)
        wd.onFrame(tsNs)
        wd.onQuality(q.passed, tsNs)
        lastPitchDeg = pitchDeg.toDouble()
        frames.push(FrameMeta(frameId, tsNs, pitchDeg.toDouble()))
        return q
    }

    @Synchronized
    fun onDetections(frameId: Long, tsNs: Long, rawBoxes: List<RawDetection>): EngineOutput {
        advance(tsNs)
        wd(tsNs).onDetection(tsNs)
        val tracks = tracker.update(rawBoxes)
        forget(tracker.removedIds)
        val record = DetectionRecord(frameId, tsNs, tracks)
        detections.push(record)

        for (t in tracks) {
            val kf = kalmans.getOrPut(t.trackId) { Kalman2D(config.kalman) }
            kf.step(tsNs, u = t.bbox.centerX.toDouble())
            kalmanLastNs[t.trackId] = maxOf(kalmanLastNs[t.trackId] ?: tsNs, tsNs)
        }
        // Depth của đúng khung này đã về trước YOLO, hoặc vật mới chưa có khoảng cách: đo bằng Depth gần nhất còn sát thời điểm
        val ld = latestDepth
        if (ld != null) {
            val sameFrame = ld.frameId == frameId
            val close = kotlin.math.abs(ld.tsNs - tsNs) <= ms(config.depthMatchToleranceMs)
            val toMeasure = if (sameFrame) tracks else if (close) tracks.filter { it.trackId !in measured } else emptyList()
            measureTracks(toMeasure, tsNs, ld.map, ld.pitchDeg)
        }

        val dMin = CameraGeometry.dMinGround(hCamM.toDouble(), calibration.intrinsics, pitchFor(frameId))
        stepMemory.observe(
            tracks.filter { classRegistry.infoOrDefault(it.classId).stepMemory }
                .map { StepCandidate(it.trackId, it.classId, it.bbox.yMax, distanceOf(it.trackId)) },
            tsNs, dMin, lastYawDeg,
        )
        return evaluate(frameId, assessObjects = true)
    }

    @Synchronized
    fun onDepthMap(frameId: Long, tsNs: Long, depthMap: FloatArray, w: Int, h: Int, inferMs: Long): EngineOutput {
        advance(tsNs)
        wd(tsNs).onDepth(tsNs)
        lastDepthInferMs = inferMs
        val map = DepthMap(depthMap, w, h)
        val pitch = pitchFor(frameId)
        latestDepth = LatestDepth(frameId, tsNs, map, pitch)

        val record = findDetection(frameId, tsNs)
        if (record != null) {
            val alive = currentTracks().mapTo(HashSet()) { it.trackId }
            measureTracks(record.tracks.filter { it.trackId in alive }, record.tsNs, map, pitch)
        }
        latestFreeSpace = freeSpaceAnalyzer.analyze(
            map, environment, pitch, hCamM.toDouble(),
            labeledBoxes = (record?.tracks ?: currentTracks()).map { it.bbox },
            frameId = frameId, timestampNs = tsNs,
        )
        return evaluate(frameId, assessObjects = false)
    }

    /** Gọi định kỳ (~100 ms). Trả về cảnh báo FAIL_SAFE khi pipeline treo / dữ liệu cũ / ảnh xấu kéo dài. */
    @Synchronized
    fun onWatchdogTick(nowNs: Long): HazardAlert? {
        advance(nowNs)
        stepMemory.expire(this.nowNs)
        val status = wd(nowNs).tick(this.nowNs)
        if (!status.emitFailSafe) return null
        return scheduler.failSafe(this.nowNs, status.faultReason ?: "STALL").alert
    }

    // ---------------------------------------------------------------- nội bộ

    private fun wd(tNs: Long): ModeAwareWatchdog = watchdog ?: ModeAwareWatchdog(tNs, mode, config.watchdog).also { watchdog = it }

    private fun advance(tNs: Long) {
        if (tNs > nowNs) nowNs = tNs
    }

    private fun ms(v: Long) = v * 1_000_000L

    private fun pitchFor(frameId: Long): Double =
        frames.toList().lastOrNull { it.frameId == frameId }?.pitchDeg ?: lastPitchDeg

    private fun currentTracks(): List<Track> = detections.latest()?.tracks ?: emptyList()

    private fun findDetection(frameId: Long, tsNs: Long): DetectionRecord? {
        val all = detections.toList()
        all.lastOrNull { it.frameId == frameId }?.let { return it }
        val nearest = all.minByOrNull { kotlin.math.abs(it.tsNs - tsNs) } ?: return null
        return if (kotlin.math.abs(nearest.tsNs - tsNs) <= ms(config.depthMatchToleranceMs)) nearest else null
    }

    private fun distanceOf(trackId: Int): Double? {
        val kf = kalmans[trackId]
        return if (kf != null && kf.hasDistance) kf.d else measured[trackId]?.distance?.dFusedM
    }

    /** Đo khoảng cách từng vật trên một bản đồ Depth chụp lúc [captureNs], rồi đưa vào Kalman (có bù trễ). */
    private fun measureTracks(tracks: List<Track>, captureNs: Long, map: DepthMap, pitch: Double) {
        for (t in tracks) {
            val info = classRegistry.infoOrDefault(t.classId)
            val dist = fusion.measure(t.bbox, map, environment, pitch, hCamM.toDouble(), info.groundContact) ?: continue
            measured[t.trackId] = Measured(dist, captureNs)
            val kf = kalmans.getOrPut(t.trackId) { Kalman2D(config.kalman) }
            val last = kalmanLastNs[t.trackId]
            if (last != null && last > captureNs) {
                // Depth về trễ hơn YOLO: đẩy số đo tới thời điểm hiện tại của bộ lọc theo tốc độ đang ước tính
                val z = dist.dFusedM + kf.dDot * (last - captureNs) / 1e9
                kf.step(last, dRaw = maxOf(0.0, z))
            } else {
                kf.step(captureNs, dRaw = dist.dFusedM)
                kalmanLastNs[t.trackId] = captureNs
            }
        }
    }

    private fun forget(ids: List<Int>) {
        if (ids.isEmpty()) return
        ids.forEach {
            kalmans.remove(it)
            kalmanLastNs.remove(it)
            measured.remove(it)
        }
        risk.forget(ids)
    }

    private fun evaluate(frameId: Long, assessObjects: Boolean): EngineOutput {
        val objects = currentTracks().map { toSpatialObject(it) }
        val staleMs = maxOf(mode.tStaleMs, config.watchdog.minStaleMs)
        val fs = latestFreeSpace?.takeIf { nowNs - it.timestampNs <= ms(staleMs) }
        val state = watchdog?.state ?: WatchdogState.NORMAL
        var scheduled: ScheduledAlert? = null
        // Khi đang FAIL_SAFE, dữ liệu không đáng tin: chỉ Watchdog được phát (qua onWatchdogTick)
        if (state != WatchdogState.FAIL_SAFE) {
            val candidates = risk.evaluate(objects, fs, stepMemory.reminders(nowNs), frameId, assessObjects)
            scheduled = scheduler.offer(candidates, nowNs)
        }
        return EngineOutput(scheduled?.alert, scheduled?.interruptsCurrent ?: false, objects, fs ?: FreeSpaceState.unknown(frameId, nowNs), state)
    }

    private fun toSpatialObject(t: Track): SpatialObject {
        val info = classRegistry.infoOrDefault(t.classId)
        val m = measured[t.trackId]
        val kf = kalmans[t.trackId]
        val frame = detections.latest()?.frameId ?: -1
        return SpatialObject(
            frameId = frame,
            trackId = t.trackId,
            classId = t.classId,
            className = info.name,
            confidence = t.confidence,
            bbox = t.bbox,
            depth = m?.let { DepthInfo(it.distance.dRawM, it.distance.dFusedM, calibration.depthSource) },
            bearingDeg = m?.distance?.bearingDeg,
            motion = if (kf != null && kf.hasDistance) Motion(kf.u, kf.uDot, kf.d, kf.dDot, kf.ttc()) else null,
        )
    }
}
