package vn.blindnav.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Lý do loại khung hình. Tên khớp `quality.reject_reason` trong contracts/frame_packet.schema.json.
 */
enum class RejectReason { TILT, LENS_COVERED, DARK, BLUR }

/** Kết quả kiểm tra một khung hình. */
data class QualityResult(
    val passed: Boolean,
    val reason: RejectReason?,
    val brightness: Double, // độ sáng trung bình 0..255
    val contrast: Double, // độ lệch chuẩn độ sáng; rất thấp = ảnh gần như một màu
    val blurScore: Double, // phương sai Laplacian; thấp = mờ
)

/**
 * Ngưỡng của QualityGate. Đây là giá trị KHỞI ĐIỂM, cần chỉnh lại theo dữ liệu thực địa (Thứ 5, 6).
 */
data class QualityGateConfig(
    // Ngưỡng nghiêng theo tài liệu Pipeline (Bước 1): |pitch| > 45° hoặc |roll| > 35° là nghiêng quá mức.
    // (Đây là ngưỡng "máy tuột/rơi", khác với hướng dẫn đeo đúng góc 10° ± 2° lúc onboarding.)
    val maxAbsPitchDeg: Double = 45.0,
    val maxAbsRollDeg: Double = 35.0,
    val minContrast: Double = 6.0, // ảnh gần như một màu (ngón tay / áo che lens)
    val minBrightness: Double = 35.0, // quá tối
    val minBlurScore: Double = 40.0, // quá mờ (rung khi bước)
    val sampleStep: Int = 2, // chỉ lấy 1 điểm ảnh mỗi 2 hàng / 2 cột cho nhanh
) {
    init {
        require(sampleStep >= 1) { "sampleStep phải >= 1" }
    }
}

/**
 * Cổng chất lượng: loại các khung hình không đáng tin TRƯỚC khi đưa vào AI / ra cảnh báo.
 *
 * Đầu vào là kênh độ sáng (Y / luma) của ảnh: mỗi byte là một điểm ảnh 0..255.
 * Trên Android, đây chính là plane Y của ảnh YUV_420_888 từ CameraX, không cần chuyển sang RGB.
 *
 * Thứ tự kiểm tra (dừng ở lỗi đầu tiên):
 *   1. TILT         – máy nghiêng sai (dùng IMU, rẻ nhất nên kiểm tra trước)
 *   2. LENS_COVERED – ảnh gần như một màu
 *   3. DARK         – quá tối
 *   4. BLUR         – quá mờ
 */
class QualityGate(private val config: QualityGateConfig = QualityGateConfig()) {

    /**
     * @param luma      mảng độ sáng, độ dài >= rowStride * height
     * @param width     chiều rộng ảnh (điểm ảnh)
     * @param height    chiều cao ảnh
     * @param pitchDeg  góc pitch từ IMU
     * @param rollDeg   góc roll từ IMU
     * @param rowStride số byte mỗi hàng (CameraX có thể > width do padding); mặc định = width
     */
    fun check(
        luma: ByteArray,
        width: Int,
        height: Int,
        pitchDeg: Double,
        rollDeg: Double,
        rowStride: Int = width,
    ): QualityResult {
        require(width >= 3 && height >= 3) { "ảnh phải tối thiểu 3x3" }
        require(rowStride >= width) { "rowStride phải >= width" }
        require(luma.size >= rowStride * (height - 1) + width) { "luma quá ngắn so với kích thước ảnh" }

        val stats = computeStats(luma, width, height, rowStride)

        val reason = when {
            abs(pitchDeg) > config.maxAbsPitchDeg ||
                abs(rollDeg) > config.maxAbsRollDeg -> RejectReason.TILT
            stats.contrast < config.minContrast -> RejectReason.LENS_COVERED
            stats.brightness < config.minBrightness -> RejectReason.DARK
            stats.blurScore < config.minBlurScore -> RejectReason.BLUR
            else -> null
        }
        return QualityResult(reason == null, reason, stats.brightness, stats.contrast, stats.blurScore)
    }

    private data class Stats(val brightness: Double, val contrast: Double, val blurScore: Double)

    private fun computeStats(luma: ByteArray, width: Int, height: Int, stride: Int): Stats {
        val step = config.sampleStep
        fun px(x: Int, y: Int): Int = luma[y * stride + x].toInt() and 0xFF

        // 1) Độ sáng trung bình + độ lệch chuẩn (độ tương phản)
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val v = px(x, y).toDouble()
                sum += v; sumSq += v * v; n++
                x += step
            }
            y += step
        }
        val mean = sum / n
        val contrast = sqrt(maxOf(0.0, sumSq / n - mean * mean))

        // 2) Độ nét: phương sai của bộ lọc Laplacian (4 hàng xóm). Ảnh nét có nhiều cạnh -> phương sai lớn.
        var lSum = 0.0
        var lSumSq = 0.0
        var m = 0
        y = 1
        while (y < height - 1) {
            var x = 1
            while (x < width - 1) {
                val lap = (px(x - 1, y) + px(x + 1, y) + px(x, y - 1) + px(x, y + 1) - 4 * px(x, y)).toDouble()
                lSum += lap; lSumSq += lap * lap; m++
                x += step
            }
            y += step
        }
        val lMean = lSum / m
        val blur = maxOf(0.0, lSumSq / m - lMean * lMean)

        return Stats(mean, contrast, blur)
    }
}
