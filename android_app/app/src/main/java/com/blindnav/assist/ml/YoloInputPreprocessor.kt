package com.blindnav.assist.ml

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bố cục tensor đầu vào của model YOLO LiteRT. */
enum class YoloInputLayout {
    /** Bố cục chuẩn theo spec TV1: `[1, 3, H, W]` (kênh R, rồi G, rồi B). */
    NCHW,

    /** Bố cục dự phòng chuẩn TFLite: `[1, H, W, 3]` (RGB xen kẽ theo từng pixel). */
    NHWC
}

/** Mô tả kích thước và bố cục đầu vào đọc được từ tensor 0 của model `.tflite`. */
data class YoloInputSpec(
    val layout: YoloInputLayout,
    val width: Int,
    val height: Int
) {
    val floatCount: Int get() = 3 * width * height
    val byteCount: Int get() = floatCount * 4
}

/**
 * Bộ tiền xử lý ảnh đầu vào cho YOLO26n LiteRT (TV3 - Ngày 4 / Thứ 5).
 * Hỗ trợ đầy đủ cả **`NCHW [1, 3, H, W]`** (spec TV1) lẫn `NHWC [1, H, W, 3]`, tái sử dụng `ByteBuffer`.
 */
object YoloInputPreprocessor {

    /** Tự suy ra bố cục (`NCHW` hoặc `NHWC`) và kích thước `(width, height)` từ shape 4 chiều của tensor input. */
    fun parseInputSpec(shape: IntArray): YoloInputSpec {
        require(shape.size == 4 && shape[0] == 1) {
            "Input tensor YOLO phải có 4 chiều [1, ...] (nhận: ${shape.contentToString()})"
        }
        return when {
            shape[1] == 3 -> YoloInputSpec(
                layout = YoloInputLayout.NCHW,
                height = shape[2],
                width = shape[3]
            )

            shape[3] == 3 -> YoloInputSpec(
                layout = YoloInputLayout.NHWC,
                height = shape[1],
                width = shape[2]
            )

            else -> throw IllegalArgumentException(
                "Không nhận diện được kênh RGB=3 trong shape ${shape.contentToString()}"
            )
        }
    }

    /** Cấp phát Direct ByteBuffer tái sử dụng cho float32 input. */
    fun allocateInputBuffer(spec: YoloInputSpec): ByteBuffer {
        return ByteBuffer.allocateDirect(spec.byteCount).order(ByteOrder.nativeOrder())
    }

    /**
     * Nạp mảng pixel `ARGB_8888` (đã đúng kích thước `width * height`) vào [destination]
     * chuẩn hóa về `[0.0f, 1.0f]` theo đúng layout `NCHW` hoặc `NHWC`.
     */
    fun fillFromArgbPixels(
        argbPixels: IntArray,
        spec: YoloInputSpec,
        destination: ByteBuffer
    ) {
        val pixelCount = spec.width * spec.height
        require(argbPixels.size >= pixelCount) {
            "Mảng pixel quá nhỏ: cần $pixelCount, nhận ${argbPixels.size}"
        }
        require(destination.capacity() >= spec.byteCount) {
            "ByteBuffer quá nhỏ: cần ${spec.byteCount}, nhận ${destination.capacity()}"
        }

        destination.rewind()
        val floatView = destination.asFloatBuffer()

        when (spec.layout) {
            YoloInputLayout.NCHW -> {
                val planeSize = pixelCount
                val gOffset = planeSize
                val bOffset = planeSize * 2
                for (i in 0 until pixelCount) {
                    val px = argbPixels[i]
                    floatView.put(i, ((px ushr 16) and 0xFF) / 255.0f)
                    floatView.put(gOffset + i, ((px ushr 8) and 0xFF) / 255.0f)
                    floatView.put(bOffset + i, (px and 0xFF) / 255.0f)
                }
            }

            YoloInputLayout.NHWC -> {
                var idx = 0
                for (i in 0 until pixelCount) {
                    val px = argbPixels[i]
                    floatView.put(idx++, ((px ushr 16) and 0xFF) / 255.0f)
                    floatView.put(idx++, ((px ushr 8) and 0xFF) / 255.0f)
                    floatView.put(idx++, (px and 0xFF) / 255.0f)
                }
            }
        }
        destination.rewind()
    }
}
