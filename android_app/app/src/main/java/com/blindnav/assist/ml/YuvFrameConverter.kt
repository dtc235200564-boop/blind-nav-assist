package com.blindnav.assist.ml

import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer

/**
 * Bản sao nhẹ một khung hình `YUV_420_888` từ CameraX để chạy song song trên 2 luồng YOLO và Depth
 * sau khi `ImageProxy.close()` đã trả buffer về cho Camera2 (tránh nghẽn 30 FPS và tránh giữ ImageProxy).
 */
class YuvFrameSnapshot(
    val frameId: Long,
    val timestampNs: Long,
    val width: Int,
    val height: Int,
    val rotationDeg: Int,
    val yPlane: ByteArray,
    val yRowStride: Int,
    val uPlane: ByteArray,
    val vPlane: ByteArray,
    val uvRowStride: Int,
    val uvPixelStride: Int
)

/**
 * Bộ trích xuất nhanh `YUV_420_888` từ CameraX `ImageProxy` sang:
 * 1. Kênh Y (`ByteArray`) cho `BlindNavCoreEngine.onCameraFrame(...)` (`QualityGate`).
 * 2. Ảnh RGB đã xoay đúng về **Portrait** & resize về `(dstW, dstH)` ghi thẳng vào Direct `ByteBuffer`
 *    (`NCHW [1, 3, H, W]` hoặc `NHWC [1, H, W, 3]`) không cấp phát Bitmap rác.
 */
object YuvFrameConverter {

    /** Trích xuất riêng kênh Y (dùng cho QualityGate trước khi quyết định có copy U/V cho ML hay không). */
    fun extractYPlane(imageProxy: ImageProxy): Pair<ByteArray, Int> {
        val plane = imageProxy.planes[0]
        val buf = plane.buffer
        val dup = buf.duplicate()
        dup.rewind()
        val bytes = ByteArray(dup.remaining())
        dup.get(bytes)
        return bytes to plane.rowStride
    }

    /** Sao chép đầy đủ Y/U/V khi khung hình đã vượt qua QualityGate và có worker ML sẵn sàng xử lý. */
    fun createSnapshot(
        frameId: Long,
        timestampNs: Long,
        imageProxy: ImageProxy,
        yPlane: ByteArray,
        yRowStride: Int
    ): YuvFrameSnapshot {
        val uPlaneObj = imageProxy.planes[1]
        val vPlaneObj = imageProxy.planes[2]

        val uDup = uPlaneObj.buffer.duplicate().apply { rewind() }
        val vDup = vPlaneObj.buffer.duplicate().apply { rewind() }
        val uBytes = ByteArray(uDup.remaining()).also { uDup.get(it) }
        val vBytes = ByteArray(vDup.remaining()).also { vDup.get(it) }

        val rot = when (imageProxy.imageInfo.rotationDegrees) {
            0, 90, 180, 270 -> imageProxy.imageInfo.rotationDegrees
            else -> 0
        }

        return YuvFrameSnapshot(
            frameId = frameId,
            timestampNs = timestampNs,
            width = imageProxy.width,
            height = imageProxy.height,
            rotationDeg = rot,
            yPlane = yPlane,
            yRowStride = yRowStride,
            uPlane = uBytes,
            vPlane = vBytes,
            uvRowStride = uPlaneObj.rowStride,
            uvPixelStride = uPlaneObj.pixelStride
        )
    }

    /**
     * Chuyển đổi trực tiếp `YUV_420_888` + xoay về Portrait (`rotationDeg`) + resize nearest-neighbor
     * sang chuẩn float32 `[0.0, 1.0]` (hoặc chuẩn hóa `ImageNet` khi [imageNet] = true) trong [destination]
     * theo layout `NCHW` hoặc `NHWC`.
     *
     * Tối ưu tốc độ: ghi vào [scratchFloat] trên heap rồi bulk-copy 1 lần vào Direct `ByteBuffer`
     * (tránh hàng trăm nghìn lời gọi `DirectFloatBuffer.put()` qua ranh giới native).
     */
    fun fillModelInputBuffer(
        snapshot: YuvFrameSnapshot,
        spec: YoloInputSpec,
        destination: ByteBuffer,
        imageNet: Boolean = false,
        scratchFloat: FloatArray? = null
    ) {
        val dstW = spec.width
        val dstH = spec.height
        val srcW = snapshot.width
        val srcH = snapshot.height
        val rot = snapshot.rotationDeg

        val planeSize = dstW * dstH
        val totalFloats = planeSize * 3
        val out = if (scratchFloat != null && scratchFloat.size >= totalFloats) {
            scratchFloat
        } else {
            FloatArray(totalFloats)
        }

        val yArr = snapshot.yPlane
        val uArr = snapshot.uPlane
        val vArr = snapshot.vPlane
        val yLen = yArr.size
        val uvLen = minOf(uArr.size, vArr.size)
        val yStride = snapshot.yRowStride
        val uvStride = snapshot.uvRowStride
        val uvPixelStride = snapshot.uvPixelStride

        val rotW = if (rot == 90 || rot == 270) srcH else srcW
        val rotH = if (rot == 90 || rot == 270) srcW else srcH

        // Tiền tính ánh xạ tọa độ 1 chiều cho dx và dy để loại bỏ nhánh `when(rot)` khỏi vòng lặp pixel.
        val transposed = (rot == 90 || rot == 270)
        val mapDy = IntArray(dstH)
        val mapDx = IntArray(dstW)
        val maxSx = (srcW - 1).coerceAtLeast(0)
        val maxSy = (srcH - 1).coerceAtLeast(0)

        when (rot) {
            90 -> {
                for (dy in 0 until dstH) mapDy[dy] = ((dy * rotH) / dstH).coerceIn(0, maxSx) // sx
                for (dx in 0 until dstW) mapDx[dx] = (srcH - 1 - (dx * rotW) / dstW).coerceIn(0, maxSy) // sy
            }

            180 -> {
                for (dy in 0 until dstH) mapDy[dy] = (srcH - 1 - (dy * rotH) / dstH).coerceIn(0, maxSy) // sy
                for (dx in 0 until dstW) mapDx[dx] = (srcW - 1 - (dx * rotW) / dstW).coerceIn(0, maxSx) // sx
            }

            270 -> {
                for (dy in 0 until dstH) mapDy[dy] = (srcW - 1 - (dy * rotH) / dstH).coerceIn(0, maxSx) // sx
                for (dx in 0 until dstW) mapDx[dx] = ((dx * rotW) / dstW).coerceIn(0, maxSy) // sy
            }

            else -> {
                for (dy in 0 until dstH) mapDy[dy] = ((dy * rotH) / dstH).coerceIn(0, maxSy) // sy
                for (dx in 0 until dstW) mapDx[dx] = ((dx * rotW) / dstW).coerceIn(0, maxSx) // sx
            }
        }

        // Gộp bước chia 255 và chuẩn hóa ImageNet thành phép nhân-cộng tuyến tính (không nhánh trong vòng lặp).
        val inv255 = 1.0f / 255.0f
        val rScale = if (imageNet) inv255 / 0.229f else inv255
        val gScale = if (imageNet) inv255 / 0.224f else inv255
        val bScale = if (imageNet) inv255 / 0.225f else inv255
        val rBias = if (imageNet) -0.485f / 0.229f else 0f
        val gBias = if (imageNet) -0.456f / 0.224f else 0f
        val bBias = if (imageNet) -0.406f / 0.225f else 0f

        val isNchw = spec.layout == YoloInputLayout.NCHW
        val gOffset = planeSize
        val bOffset = planeSize * 2

        if (transposed) {
            val syYOffsets = IntArray(dstW) { mapDx[it] * yStride }
            val syUvOffsets = IntArray(dstW) { (mapDx[it] shr 1) * uvStride }
            var outIdx = 0
            var nhwcIdx = 0

            for (dy in 0 until dstH) {
                val sx = mapDy[dy]
                val sxUv = (sx shr 1) * uvPixelStride
                for (dx in 0 until dstW) {
                    val yIdx = syYOffsets[dx] + sx
                    val uvIdx = syUvOffsets[dx] + sxUv

                    val yVal = if (yIdx < yLen) (yArr[yIdx].toInt() and 0xFF) else 0
                    val uVal = if (uvIdx < uvLen) (uArr[uvIdx].toInt() and 0xFF) - 128 else 0
                    val vVal = if (uvIdx < uvLen) (vArr[uvIdx].toInt() and 0xFF) - 128 else 0

                    var r = yVal + 1.370705f * vVal
                    var g = yVal - 0.337633f * uVal - 0.698001f * vVal
                    var b = yVal + 1.732446f * uVal

                    r = (if (r <= 0f) 0f else if (r >= 255f) 255f else r) * rScale + rBias
                    g = (if (g <= 0f) 0f else if (g >= 255f) 255f else g) * gScale + gBias
                    b = (if (b <= 0f) 0f else if (b >= 255f) 255f else b) * bScale + bBias

                    if (isNchw) {
                        out[outIdx] = r
                        out[gOffset + outIdx] = g
                        out[bOffset + outIdx] = b
                        outIdx++
                    } else {
                        out[nhwcIdx++] = r
                        out[nhwcIdx++] = g
                        out[nhwcIdx++] = b
                    }
                }
            }
        } else {
            val sxUvOffsets = IntArray(dstW) { (mapDx[it] shr 1) * uvPixelStride }
            var outIdx = 0
            var nhwcIdx = 0

            for (dy in 0 until dstH) {
                val sy = mapDy[dy]
                val yRow = sy * yStride
                val uvRow = (sy shr 1) * uvStride
                for (dx in 0 until dstW) {
                    val yIdx = yRow + mapDx[dx]
                    val uvIdx = uvRow + sxUvOffsets[dx]

                    val yVal = if (yIdx < yLen) (yArr[yIdx].toInt() and 0xFF) else 0
                    val uVal = if (uvIdx < uvLen) (uArr[uvIdx].toInt() and 0xFF) - 128 else 0
                    val vVal = if (uvIdx < uvLen) (vArr[uvIdx].toInt() and 0xFF) - 128 else 0

                    var r = yVal + 1.370705f * vVal
                    var g = yVal - 0.337633f * uVal - 0.698001f * vVal
                    var b = yVal + 1.732446f * uVal

                    r = (if (r <= 0f) 0f else if (r >= 255f) 255f else r) * rScale + rBias
                    g = (if (g <= 0f) 0f else if (g >= 255f) 255f else g) * gScale + gBias
                    b = (if (b <= 0f) 0f else if (b >= 255f) 255f else b) * bScale + bBias

                    if (isNchw) {
                        out[outIdx] = r
                        out[gOffset + outIdx] = g
                        out[bOffset + outIdx] = b
                        outIdx++
                    } else {
                        out[nhwcIdx++] = r
                        out[nhwcIdx++] = g
                        out[nhwcIdx++] = b
                    }
                }
            }
        }

        destination.rewind()
        destination.asFloatBuffer().put(out, 0, totalFloats)
        destination.rewind()
    }
}
