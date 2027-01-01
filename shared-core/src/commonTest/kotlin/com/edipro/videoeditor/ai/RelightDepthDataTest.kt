package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelightDepthDataTest {

    // ---------------------------------------------------------------- codec

    @Test
    fun codecRoundTripKeepsSixteenBitPrecision() {
        val rnd = Random(5)
        val values = FloatArray(5000) { rnd.nextFloat() } + floatArrayOf(0f, 1f, 0.5f, 1e-6f, 0.9999999f)
        val decoded = RelightDepthCodec.decodeArgb(RelightDepthCodec.encodeToArgb(values))
        for (i in values.indices) {
            assertTrue(abs(decoded[i] - values[i]) <= 0.5f / 65535f + 1e-7f, "value ${values[i]} decoded as ${decoded[i]}")
        }
    }

    @Test
    fun codecLayoutIsHighLowHighAndOpaque() {
        val code = 0xA37C
        val px = RelightDepthCodec.codeToArgb(code)
        assertEquals(0xFF, px ushr 24)
        assertEquals(0xA3, (px ushr 16) and 0xFF)
        assertEquals(0x7C, (px ushr 8) and 0xFF)
        assertEquals(0xA3, px and 0xFF)
        assertEquals(code, RelightDepthCodec.argbToCode(px))
        assertEquals(0, RelightDepthCodec.encode16(-3f))
        assertEquals(0, RelightDepthCodec.encode16(Float.NaN))
        assertEquals(65535, RelightDepthCodec.encode16(7f))
    }

    @Test
    fun legacyGrayDepthDecodesExactlyAsValueOver255() {
        for (v in 0..255) {
            val legacy = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            assertEquals(v / 255f, RelightDepthCodec.decodeArgbPixel(legacy), "legacy gray $v")
            assertEquals(v / 255f, RelightDepthCodec.decodeGray8(v), "8-bit gray sample $v")
        }
        val planes = RelightDepthCodec.decodePlanes(IntArray(256) { it }, null)
        for (v in 0..255) assertEquals(v / 255f, planes[v])
        assertEquals(1f, RelightDepthCodec.decodeGray16(65535))
        assertEquals(0.5f, RelightDepthCodec.decodeGray16(32768), 1e-4f)
    }

    @Test
    fun oldReadersStillSeeTheHighByte() {
        val px = RelightDepthCodec.encodeArgbPixel(0.73f)
        val hi = RelightDepthCodec.encode16(0.73f) ushr 8
        assertEquals(hi, (px ushr 16) and 0xFF, "desktop read RED")
        assertEquals(hi, px and 0xFF, "Android read BLUE")
    }

    // ---------------------------------------------------------------- orientation twin of the image operation

    @Test
    fun orientIsTheExactTwinOfCropAndFlipPixels() {
        val w = 37
        val h = 23
        val pixels = IntArray(w * h) { it }
        val grid = RelightDepthGrid(w, h, FloatArray(w * h) { it.toFloat() })
        val crops = listOf(
            CropRectConfig(),
            CropRectConfig(left = 0.1f, top = 0.2f, right = 0.85f, bottom = 0.9f),
            CropRectConfig(left = 0.33f, top = 0f, right = 1f, bottom = 0.61f)
        )
        for (crop in crops) for (flipH in listOf(false, true)) for (flipV in listOf(false, true)) for (turns in -1..4) {
            val img = VisualFxProcessor.cropAndFlipPixels(pixels, w, h, crop, flipH, flipV, turns)
            val oriented = RelightDepthOps.orient(grid, crop, flipH, flipV, turns, sourceWidth = w, sourceHeight = h)
            assertEquals(img.width, oriented.width, "width for $crop $flipH $flipV $turns")
            assertEquals(img.height, oriented.height, "height for $crop $flipH $flipV $turns")
            for (i in 0 until img.width * img.height) {
                assertEquals(img.pixels[i].toFloat(), oriented.values[i], "value $i for $crop $flipH $flipV $turns")
            }
        }
    }

    @Test
    fun orientCropOnCoarserGridKeepsTheSameNormalizedWindow() {
        // Depth grid at half the image resolution holding its own u coordinate: the cropped grid must span the same
        // normalized window as the cropped image.
        val sw = 200
        val sh = 100
        val dW = 100
        val dH = 50
        val grid = RelightDepthGrid(dW, dH, FloatArray(dW * dH) { i -> (i % dW + 0.5f) / dW })
        val crop = CropRectConfig(left = 0.25f, top = 0f, right = 0.75f, bottom = 1f)
        val out = RelightDepthOps.orient(grid, crop, sourceWidth = sw, sourceHeight = sh)
        assertEquals(50, out.width)
        assertEquals(0.255f, out.values[0], 0.006f)
        assertEquals(0.745f, out.values[out.width - 1], 0.006f)
    }

    @Test
    fun blendInterpolatesAndResamplesMismatchedGrids() {
        val a = RelightDepthGrid(4, 2, FloatArray(8) { 0.2f })
        val b = RelightDepthGrid(2, 1, FloatArray(2) { 0.6f })
        val mid = RelightDepthOps.blend(a, b, 0.5f)
        assertEquals(4, mid.width)
        for (v in mid.values) assertEquals(0.4f, v, 1e-5f)
        assertTrue(RelightDepthOps.blend(a, b, 0f) === a)
        assertEquals(0.6f, RelightDepthOps.blend(a, b, 1f).values[0], 1e-6f)
    }

    @Test
    fun resampleAreaAveragesWhenShrinking() {
        val src = RelightDepthGrid(4, 1, floatArrayOf(0f, 1f, 0f, 1f))
        val half = RelightDepthOps.resample(src, 2, 1)
        assertContentEquals(floatArrayOf(0.5f, 0.5f), half.values)
        val up = RelightDepthOps.resample(RelightDepthGrid(2, 1, floatArrayOf(0f, 1f)), 4, 1)
        assertEquals(0f, up.values[0], 1e-6f)
        assertEquals(0.25f, up.values[1], 1e-6f)
        assertEquals(0.75f, up.values[2], 1e-6f)
        assertEquals(1f, up.values[3], 1e-6f)
    }

    @Test
    fun grayThumbnailAveragesEachCell() {
        // 8x4 image: left half black, right half white -> 2x1 thumbnail = black | white; 1x1 = mid gray.
        val px = IntArray(32) { i -> if (i % 8 < 4) (0xFF shl 24) else -1 }
        val two = RelightDepthOps.grayThumbnail(px, 8, 4, 2, 1)
        assertEquals(0xFF000000.toInt(), two[0])
        assertEquals(-1, two[1])
        val one = RelightDepthOps.grayThumbnail(px, 8, 4, 1, 1)
        assertEquals(128, (one[0] ushr 16) and 0xFF)
        // Thumbnail larger than the image (tiny sources) still fills every cell.
        val big = RelightDepthOps.grayThumbnail(px, 8, 4, 16, 8)
        assertEquals(0xFF000000.toInt(), big[0])
        assertEquals(-1, big[15])
        // Luma weights: pure green is brighter than pure blue.
        val g = RelightDepthOps.grayThumbnail(intArrayOf(0xFF00FF00.toInt()), 1, 1, 1, 1)[0] and 0xFF
        val b = RelightDepthOps.grayThumbnail(intArrayOf(0xFF0000FF.toInt()), 1, 1, 1, 1)[0] and 0xFF
        assertEquals(150, g)
        assertEquals(29, b)
    }

    // ---------------------------------------------------------------- frame lookup

    private val video = RelightData(
        hasAiDepthMap = true,
        isVideoSequence = true,
        frameDir = "/d",
        frameFps = 20,
        frameCount = 10,
        startFrameIndex = 3
    )

    @Test
    fun depthFrameLookupRoundsToTheNearestAnalysedFrame() {
        assertEquals("/d/depth_00004.png", video.resolveDepthFramePath(74L)) // 1.48 -> 1
        assertEquals("/d/depth_00005.png", video.resolveDepthFramePath(76L)) // 1.52 -> 2
        assertEquals("/d/src_00005.jpg", video.resolveSourceFramePath(76L))
        assertEquals("/d/depth_00012.png", video.resolveDepthFramePath(60_000L))
        assertEquals("/d/depth_00003.png", video.resolveDepthFramePath(-50L))
    }

    @Test
    fun depthRequestCarriesTheFramePairAndBlend() {
        val r = assertNotNull(video.resolveDepthRequest(74L))
        assertEquals("/d/depth_00004.png", r.pathA)
        assertEquals("/d/depth_00005.png", r.pathB)
        assertEquals(0.48f, r.blend, 1e-4f)
        assertTrue(r.isBlended)
        val end = assertNotNull(video.resolveDepthRequest(60_000L))
        assertEquals(end.pathA, end.pathB)
        assertEquals(0f, end.blend)
        val photo = RelightData(hasAiDepthMap = true, depthImagePath = "/p/depth_photo.png")
        assertEquals(RelightDepthRequest(pathA = "/p/depth_photo.png"), photo.resolveDepthRequest(1234L))
        assertNull(RelightData(hasAiDepthMap = false, depthImagePath = "/p/x.png").resolveDepthRequest(0L))
        val oriented = r.oriented(CropRectConfig(left = 0.1f), true, false, -1, 640, 360)
        assertEquals(3, oriented.rotateQuarterTurns)
        assertEquals(640, oriented.sourceWidth)
        assertEquals(r.pathB, oriented.pathB)
    }

    // ---------------------------------------------------------------- analysis plan

    @Test
    fun analysisPlanCoversTheWholeClip() {
        assertEquals(20, RelightAnalysisPlan.fps(20, 10_000L))
        assertEquals(22, RelightAnalysisPlan.fps(30, 40_000L))
        assertEquals(12, RelightAnalysisPlan.fps(20, 100_000L))
        assertEquals(12, RelightAnalysisPlan.fps(5, 1_000L))
        assertEquals(30, RelightAnalysisPlan.fps(60, 1_000L))
        assertEquals(201, RelightAnalysisPlan.frameCount(20, 10_000L, 3600))
        assertEquals(3600, RelightAnalysisPlan.frameCount(12, 1_000_000L, 3600))
        assertEquals(2, RelightAnalysisPlan.frameCount(12, 0L, 3600))
        for (dur in listOf(3_000L, 45_000L, 75_000L, 120_000L, 299_000L)) {
            val fps = RelightAnalysisPlan.fps(20, dur)
            val frames = RelightAnalysisPlan.frameCount(fps, dur, 3600)
            assertTrue((frames - 1) * 1000L / fps >= dur, "frames $frames at $fps fps do not reach $dur ms")
        }
        assertEquals(6, RelightAnalysisPlan.stabilizerRadius(12))
    }

    // ---------------------------------------------------------------- temporal range stabilisation

    private fun frameWithSubject(hiOutlier: Boolean): FloatArray {
        val w = 40
        val h = 40
        return FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                hiOutlier && y < 4 -> 9f // a hand near the lens: 10% of the pixels much closer
                x in 10 until 30 && y >= 8 -> 4f // the person
                else -> 1f // background
            }
        }
    }

    @Test
    fun stabilizerEmitsEveryFrameInOrderAndRepeatsFailures() {
        val st = RelightDepthRangeStabilizer(radiusFrames = 3)
        val out = ArrayList<RelightDepthRangeStabilizer.Frame>()
        repeat(5) { out += st.push(frameWithSubject(false), 40, 40) }
        out += st.pushRepeat()
        repeat(4) { out += st.push(frameWithSubject(false), 40, 40) }
        out += st.finish()
        assertEquals(10, st.pushedCount)
        assertEquals((0 until 10).toList(), out.map { it.index })
        // Constant input: identical to the single-frame normalization.
        val single = Relight3DRenderer.normalizeAndSmoothDepth(frameWithSubject(false), 40, 40)
        for (f in out) assertContentEquals(single, f.depth01)
    }

    @Test
    fun stabilizerDampsRangeJumpsBetweenFrames() {
        val frames = (0 until 11).map { frameWithSubject(hiOutlier = it == 5) }
        val perFrame = frames.map { Relight3DRenderer.normalizeAndSmoothDepth(it, 40, 40) }
        val st = RelightDepthRangeStabilizer(radiusFrames = 4)
        val stable = ArrayList<RelightDepthRangeStabilizer.Frame>()
        for (f in frames) stable += st.push(f, 40, 40)
        stable += st.finish()
        val probe = 30 * 40 + 20 // inside the person, away from the outlier rows
        val jumpPerFrame = abs(perFrame[5][probe] - perFrame[4][probe])
        val jumpStable = abs(stable[5].depth01[probe] - stable[4].depth01[probe])
        assertTrue(jumpPerFrame > 0.2f, "test setup: per-frame jump $jumpPerFrame")
        assertTrue(jumpStable < jumpPerFrame * 0.5f, "stabilised jump $jumpStable vs per-frame $jumpPerFrame")
        var maxStep = 0f
        for (k in 1 until stable.size) maxStep = max(maxStep, abs(stable[k].depth01[probe] - stable[k - 1].depth01[probe]))
        assertTrue(maxStep < jumpPerFrame, "stabilised sequence still jumps by $maxStep")
    }
}
