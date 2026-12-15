package vn.blindnav.core

/** Thông số trong của camera (từ intrinsics.json của TV2), tính theo pixel của ảnh Portrait [width]×[height]. */
data class Intrinsics(
    val width: Int,
    val height: Int,
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
) {
    init {
        require(width > 0 && height > 0 && fx > 0 && fy > 0) { "intrinsics không hợp lệ" }
    }
}

/** Hiệu chuẩn affine Z_c = a·D_raw + b (TV2 fit Huber riêng cho trong nhà / ngoài trời). */
data class AffineParams(val a: Double, val b: Double) {
    fun apply(dRaw: Double): Double = a * dRaw + b
}

/** Nguồn độ sâu, khớp enum `depth.source` của spatial_object.schema.json. */
enum class DepthSource { YOLO26N_DEPTH, DEPTH_ANYTHING_V2, PLAN_B }

/**
 * Cấu hình hiệu chuẩn thiết bị, đọc từ `ai_pipeline/depth/data/device_calibration.json` (TV2).
 *
 * @param roiInnerRatio      lấy vùng lõi ở giữa khung, rộng/cao bằng tỉ lệ này của khung (bỏ viền nền)
 * @param roiPercentile      lấy phân vị này của độ sâu trong vùng lõi (25 = nghiêng về phần gần nhất của vật)
 * @param headZoneMaxYNorm   vùng "ngang đầu" là phần ảnh có y ≤ giá trị này (0.33 = một phần ba trên)
 * @param headHazardThresholdM vật ngang đầu trong khoảng này thì là H3
 * @param dropoffDeltaZM     mặt đất thấp hơn mức bình thường quá giá trị này thì là hụt chân (H2)
 */
data class CalibrationConfig(
    val intrinsics: Intrinsics,
    val affineIndoor: AffineParams,
    val affineOutdoor: AffineParams,
    val depthSource: DepthSource = DepthSource.DEPTH_ANYTHING_V2,
    val roiInnerRatio: Double = 0.50,
    val roiPercentile: Double = 25.0,
    val headZoneMaxYNorm: Double = 0.33,
    val headHazardThresholdM: Double = 3.0,
    val dropoffDeltaZM: Double = 0.40,
) {
    init {
        require(roiInnerRatio in 0.05..1.0) { "roi_inner_ratio phải trong 0.05..1" }
        require(roiPercentile in 0.0..100.0) { "roi_percentile phải trong 0..100" }
    }

    fun affineFor(env: Environment): AffineParams = if (env == Environment.INDOOR) affineIndoor else affineOutdoor

    companion object {
        /**
         * Giá trị MẪU lấy từ tài liệu phân chia nhiệm vụ (chưa phải số đo thật của OnePlus Ace 3V).
         * Chỉ dùng cho test / chạy thử khi TV2 chưa bàn giao device_calibration.json.
         */
        val SAMPLE = CalibrationConfig(
            intrinsics = Intrinsics(width = 480, height = 640, fx = 560.2, fy = 560.2, cx = 240.0, cy = 320.0),
            affineIndoor = AffineParams(1.04, -0.08),
            affineOutdoor = AffineParams(1.12, -0.15),
            depthSource = DepthSource.YOLO26N_DEPTH,
        )

        /**
         * Đọc nội dung device_calibration.json. Hỗ trợ hai cách ghi hệ số:
         *  - `"affine": {"INDOOR": {"a":..,"b":..}, "OUTDOOR": {...}}` (mẫu trong tài liệu)
         *  - `"a_in", "b_in", "a_out", "b_out"` ở cấp ngoài cùng
         */
        fun fromJson(text: String): CalibrationConfig {
            @Suppress("UNCHECKED_CAST")
            val root = MiniJson.parse(text) as? Map<String, Any?> ?: throw IllegalArgumentException("device_calibration.json phải là một object")

            fun num(m: Map<String, Any?>, k: String): Double =
                (m[k] as? Double) ?: throw IllegalArgumentException("thiếu số '$k' trong device_calibration.json")

            @Suppress("UNCHECKED_CAST")
            fun obj(m: Map<String, Any?>, k: String): Map<String, Any?>? = m[k] as? Map<String, Any?>

            val intrMap = obj(root, "intrinsics") ?: throw IllegalArgumentException("thiếu 'intrinsics'")
            val intr = Intrinsics(
                width = num(intrMap, "width").toInt(),
                height = num(intrMap, "height").toInt(),
                fx = num(intrMap, "fx"),
                fy = num(intrMap, "fy"),
                cx = num(intrMap, "cx"),
                cy = num(intrMap, "cy"),
            )
            val affine = obj(root, "affine")
            val (inP, outP) = if (affine != null) {
                val i = obj(affine, "INDOOR") ?: throw IllegalArgumentException("thiếu affine.INDOOR")
                val o = obj(affine, "OUTDOOR") ?: throw IllegalArgumentException("thiếu affine.OUTDOOR")
                AffineParams(num(i, "a"), num(i, "b")) to AffineParams(num(o, "a"), num(o, "b"))
            } else {
                AffineParams(num(root, "a_in"), num(root, "b_in")) to AffineParams(num(root, "a_out"), num(root, "b_out"))
            }
            val sourceName = (obj(root, "depth_model")?.get("source") as? String) ?: (root["depth_source"] as? String)
            val source = DepthSource.entries.firstOrNull { it.name == sourceName } ?: DepthSource.DEPTH_ANYTHING_V2
            fun opt(k: String, def: Double) = (root[k] as? Double) ?: def
            return CalibrationConfig(
                intrinsics = intr,
                affineIndoor = inP,
                affineOutdoor = outP,
                depthSource = source,
                roiInnerRatio = opt("roi_inner_ratio", 0.50),
                roiPercentile = opt("roi_percentile", 25.0),
                headZoneMaxYNorm = opt("head_zone_max_y_norm", 0.33),
                headHazardThresholdM = opt("head_hazard_threshold_m", 3.0),
                dropoffDeltaZM = opt("dropoff_delta_z_m", 0.40),
            )
        }
    }
}
