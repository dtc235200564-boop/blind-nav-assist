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
     * sang chuẩn float32 `[0.0, 1.0]` trong [destination] theo layout `NCHW` hoặc `NHWC`.
     */
    fun fillModelInputBuffer(
        snapshot: YuvFrameSnapshot,
        spec: YoloInputSpec,
        destination: ByteBuffer,
        imageNet: Boolean = false
    ) {
        val dstW = spec.width
        val dstH = spec.height
        val srcW = snapshot.width
        val srcH = snapshot.height
        val rot = snapshot.rotationDeg

        // Kích thước sau khi xoay về Portrait
        val rotW = if (rot == 90 || rot == 270) srcH else srcW
        val rotH = if (rot == 90 || rot == 270) srcW else srcH

        destination.rewind()
        val floatBuf = destination.asFloatBuffer()
        val planeSize = dstW * dstH
        val gOffset = planeSize
        val bOffset = planeSize * 2

        val yArr = snapshot.yPlane
        val uArr = snapshot.uPlane
        val vArr = snapshot.vPlane
        val yStride = snapshot.yRowStride
        val uvStride = snapshot.uvRowStride
        val uvPixelStride = snapshot.uvPixelStride

        var outIdx = 0
        var nhwcIdx = 0

        for (dy in 0 until dstH) {
            val ry = (dy * rotH) / dstH
            for (dx in 0 until dstW) {
                val rx = (dx * rotW) / dstW

                // Ánh xạ ngược tọa độ Portrait (rx, ry) về tọa độ cảm biến gốc (sx, sy)
                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> {
                        sx = ry
                        sy = (srcH - 1 - rx).coerceIn(0, srcH - 1)
                    }

                    180 -> {
                        sx = (srcW - 1 - rx).coerceIn(0, srcW - 1)
                        sy = (srcH - 1 - ry).coerceIn(0, srcH - 1)
                    }

                    270 -> {
                        sx = (srcW - 1 - ry).coerceIn(0, srcW - 1)
                        sy = rx.coerceIn(0, srcH - 1)
                    }

                    else -> {
                        sx = rx.coerceIn(0, srcW - 1)
                        sy = ry.coerceIn(0, srcH - 1)
                    }
                }

                val yIdx = sy * yStride + sx
                val uvIdx = (sy shr 1) * uvStride + (sx shr 1) * uvPixelStride

                val yVal = if (yIdx in yArr.indices) (yArr[yIdx].toInt() and 0xFF) else 0
                val uVal = if (uvIdx in uArr.indices) (uArr[uvIdx].toInt() and 0xFF) - 128 else 0
                val vVal = if (uvIdx in vArr.indices) (vArr[uvIdx].toInt() and 0xFF) - 128 else 0

                var r = (yVal + 1.370705f * vVal).coerceIn(0f, 255f) / 255.0f
                var g = (yVal - 0.337633f * uVal - 0.698001f * vVal).coerceIn(0f, 255f) / 255.0f
                var b = (yVal + 1.732446f * uVal).coerceIn(0f, 255f) / 255.0f

                if (imageNet) {
                    r = (r - 0.485f) / 0.229f
                    g = (g - 0.456f) / 0.224f
                    b = (b - 0.406f) / 0.225f
                }
                if (spec.layout == YoloInputLayout.NCHW) {
                    floatBuf.put(outIdx, r)
                    floatBuf.put(gOffset + outIdx, g)
                    floatBuf.put(bOffset + outIdx, b)
                    outIdx++
                } else {
                    floatBuf.put(nhwcIdx++, r)
                    floatBuf.put(nhwcIdx++, g)
                    floatBuf.put(nhwcIdx++, b)
                }
            }
        }
        destination.rewind()
    }
}
