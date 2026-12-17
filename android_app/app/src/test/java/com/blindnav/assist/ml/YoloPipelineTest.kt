package com.blindnav.assist.ml

import com.blindnav.assist.benchmark.ModelFileOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho bộ tiền xử lý NCHW/NHWC ([YoloInputPreprocessor]),
 * giải mã output `[1, 84, N]` + lọc 6 lớp COCO + NMS ([YoloPostProcessor]),
 * và logic đề xuất 416 vs 512 ([YoloBenchmarkRunner.buildRecommendation]).
 */
class YoloPipelineTest {

    @Test
    fun inputPreprocessor_parsesNchwAndNhwc_andWritesCorrectChannelPlanes() {
        val nchwSpec = YoloInputPreprocessor.parseInputSpec(intArrayOf(1, 3, 2, 2))
        assertEquals(YoloInputLayout.NCHW, nchwSpec.layout)
        assertEquals(2, nchwSpec.width)
        assertEquals(2, nchwSpec.height)

        val buf = YoloInputPreprocessor.allocateInputBuffer(nchwSpec)
        // 4 pixel: (R=255,G=0,B=0), (0,255,0), (0,0,255), (255,255,255)
        val pixels = intArrayOf(
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFFFFFFFF.toInt()
        )
        YoloInputPreprocessor.fillFromArgbPixels(pixels, nchwSpec, buf)
        val floats = FloatArray(nchwSpec.floatCount)
        buf.asFloatBuffer().get(floats)

        // Kênh R [0..3]: 1, 0, 0, 1
        assertEquals(1f, floats[0], 1e-4f)
        assertEquals(0f, floats[1], 1e-4f)
        assertEquals(0f, floats[2], 1e-4f)
        assertEquals(1f, floats[3], 1e-4f)
        // Kênh G [4..7]: 0, 1, 0, 1
        assertEquals(0f, floats[4], 1e-4f)
        assertEquals(1f, floats[5], 1e-4f)
        // Kênh B [8..11]: 0, 0, 1, 1
        assertEquals(1f, floats[10], 1e-4f)
        assertEquals(1f, floats[11], 1e-4f)

        val nhwcSpec = YoloInputPreprocessor.parseInputSpec(intArrayOf(1, 416, 416, 3))
        assertEquals(YoloInputLayout.NHWC, nhwcSpec.layout)
        assertEquals(416, nhwcSpec.width)
    }

    @Test
    fun postProcessor_decodesChannelsFirst1x84xN_filters6CocoClasses_andAppliesNms() {
        val channels = 84
        val numBoxes = 4
        val out = FloatArray(channels * numBoxes)

        fun setBox(i: Int, cx: Float, cy: Float, w: Float, h: Float, cocoCls: Int, score: Float) {
            out[0 * numBoxes + i] = cx
            out[1 * numBoxes + i] = cy
            out[2 * numBoxes + i] = w
            out[3 * numBoxes + i] = h
            out[(4 + cocoCls) * numBoxes + i] = score
        }

        // Box 0: person (COCO 0) tại tâm (208, 208), size 100x200 trên ảnh 416x416, score 0.90
        setBox(0, 208f, 208f, 100f, 200f, cocoCls = 0, score = 0.90f)
        // Box 1: person chồng lấn rất sát Box 0 (score 0.75) -> phải bị NMS loại bỏ
        setBox(1, 210f, 208f, 100f, 200f, cocoCls = 0, score = 0.75f)
        // Box 2: chair (COCO 56) -> thuộc 6 lớp cho phép, phải giữ lại với className="chair"
        setBox(2, 100f, 300f, 80f, 80f, cocoCls = 56, score = 0.82f)
        // Box 3: dog (COCO 16) -> KHÔNG thuộc 6 lớp cho phép, phải bị lọc bỏ
        setBox(3, 320f, 320f, 60f, 60f, cocoCls = 16, score = 0.95f)

        val detections = YoloPostProcessor.decodeAndNms(
            flatOutput = out,
            outputShape = intArrayOf(1, channels, numBoxes),
            inputWidth = 416,
            inputHeight = 416,
            confThreshold = 0.25f,
            iouThreshold = 0.45f
        )

        assertEquals(2, detections.size)
        assertEquals("person", detections[0].className)
        assertEquals(0, detections[0].classId)
        assertEquals(0.90f, detections[0].confidence, 1e-4f)
        assertEquals("chair", detections[1].className)
        assertEquals(4, detections[1].classId)
        assertTrue(detections[0].bbox.xMin in 0f..1f && detections[0].bbox.xMax in 0f..1f)
    }

    @Test
    fun yoloBenchmarkRecommendation_prefers512WhenBothReach15Fps() {
        val r416 = YoloBenchmarkResult(
            modelName = "yolo26n_coco_416_fp32.tflite",
            origin = ModelFileOrigin.EXTERNAL_APP_DIR,
            inputWidth = 416,
            inputHeight = 416,
            measuredRuns = 30,
            fpsFromMean = 24.0,
            meetsTarget15Fps = true
        )
        val r512 = YoloBenchmarkResult(
            modelName = "yolo26n_coco_512_fp32.tflite",
            origin = ModelFileOrigin.EXTERNAL_APP_DIR,
            inputWidth = 512,
            inputHeight = 512,
            measuredRuns = 30,
            fpsFromMean = 17.5,
            meetsTarget15Fps = true
        )

        val note = YoloBenchmarkRunner.buildRecommendation(listOf(r416, r512))
        assertTrue("Khi 512px đã đạt ≥15 FPS thì ưu tiên 512px", note.contains("512"))
    }
}
