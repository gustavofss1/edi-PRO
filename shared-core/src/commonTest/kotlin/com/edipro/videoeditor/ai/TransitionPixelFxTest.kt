package com.edipro.videoeditor.ai

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TransitionPixelFxTest {

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    private fun red(c: Int) = (c shr 16) and 0xFF
    private fun green(c: Int) = (c shr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF
    private fun alpha(c: Int) = (c ushr 24) and 0xFF

    /** Deterministic "photo": gradients plus a checker so blurs and masks have detail. */
    private fun testImage(w: Int, h: Int, seed: Int): IntArray = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val checker = if (((x / 7) + (y / 5) + seed) % 2 == 0) 60 else 0
        argb(255, (x * 255 / w + checker + seed * 40) % 256, (y * 255 / h + seed * 90) % 256, (checker * 3 + seed * 20) % 256)
    }

    private fun solid(n: Int, c: Int) = IntArray(n) { c }

    private fun assertClose(expected: Int, actual: Int, tol: Int = 1, msg: String = "") {
        for (shift in intArrayOf(24, 16, 8, 0)) {
            val e = (expected ushr shift) and 0xFF
            val a = (actual ushr shift) and 0xFF
            assertTrue(abs(e - a) <= tol, "canal>>$shift esperado $e obtido $a $msg")
        }
    }

    @Test
    fun crossfadeAndMaskBlendHitBothEndsAndTheMiddle() {
        val a = solid(4, argb(255, 0, 100, 200))
        val b = solid(4, argb(255, 200, 100, 0))
        val out = IntArray(4)
        TransitionPixelFx.crossfade(a, b, out, 4, 0f)
        assertContentEquals(a, out)
        TransitionPixelFx.crossfade(a, b, out, 4, 1f)
        assertContentEquals(b, out)
        TransitionPixelFx.crossfade(a, b, out, 4, 0.5f)
        assertClose(argb(255, 100, 100, 100), out[0])

        val mask = byteArrayOf(0, 255.toByte(), 128.toByte(), 64)
        TransitionPixelFx.maskBlend(a, b, mask, out, 4)
        assertEquals(a[0], out[0])
        assertEquals(b[1], out[1])
        assertClose(argb(255, 100, 100, 100), out[2], 2)
        assertClose(argb(255, 50, 100, 150), out[3], 2)
    }

    @Test
    fun lumaDissolveRevealsShadowsFirst() {
        val dark = argb(255, 10, 10, 10)
        val bright = argb(255, 240, 240, 240)
        val a = intArrayOf(dark, bright)
        val b = solid(2, argb(255, 255, 0, 0))
        val out = IntArray(2)
        TransitionPixelFx.lumaDissolve(a, b, out, 2, 0f)
        assertContentEquals(a, out)
        TransitionPixelFx.lumaDissolve(a, b, out, 2, 1f)
        assertContentEquals(b, out)
        TransitionPixelFx.lumaDissolve(a, b, out, 2, 0.45f)
        assertEquals(b[0], out[0], "sombra já deve mostrar o próximo clipe")
        assertEquals(bright, out[1], "realce ainda mostra o clipe atual")
    }

    @Test
    fun diagonalWipeGoesFromTopLeftToBottomRight() {
        val w = 64
        val h = 112
        val a = testImage(w, h, 0)
        val b = testImage(w, h, 1)
        val out = IntArray(w * h)
        TransitionPixelFx.diagonalWipe(a, b, out, w, h, 0f)
        assertContentEquals(a, out)
        TransitionPixelFx.diagonalWipe(a, b, out, w, h, 1f)
        assertContentEquals(b, out)
        TransitionPixelFx.diagonalWipe(a, b, out, w, h, 0.5f)
        assertEquals(b[0], out[0])
        assertEquals(a[w * h - 1], out[w * h - 1])
    }

    @Test
    fun horizontalPushPlacesBothClipsSideBySide() {
        val w = 10
        val h = 3
        val a = IntArray(w * h) { it % w }
        val b = IntArray(w * h) { 100 + it % w }
        val out = IntArray(w * h)
        TransitionPixelFx.composeHorizontalPush(a, b, out, w, h, 0)
        assertContentEquals(a, out)
        TransitionPixelFx.composeHorizontalPush(a, b, out, w, h, w)
        assertContentEquals(b, out)
        TransitionPixelFx.composeHorizontalPush(a, b, out, w, h, 4)
        assertContentEquals(intArrayOf(4, 5, 6, 7, 8, 9, 100, 101, 102, 103), out.copyOfRange(w, 2 * w))
        TransitionPixelFx.composeHorizontalPush(a, b, out, w, h, -3)
        assertContentEquals(intArrayOf(107, 108, 109, 0, 1, 2, 3, 4, 5, 6), out.copyOfRange(0, w))
    }

    @Test
    fun boxBlursKeepFlatAreasAndSpreadDetailSymmetrically() {
        val w = 41
        val h = 41
        val flat = solid(w * h, argb(255, 90, 140, 30))
        val out = IntArray(w * h)
        TransitionPixelFx.boxBlurHorizontal(flat, out, w, h, 6.4f)
        assertContentEquals(flat, out)
        TransitionPixelFx.boxBlurVertical(flat, out, w, h, 6.4f)
        assertContentEquals(flat, out)

        val impulse = solid(w * h, argb(255, 0, 0, 0))
        impulse[20 * w + 20] = argb(255, 255, 255, 255)
        TransitionPixelFx.boxBlurHorizontal(impulse, out, w, h, 2f)
        // radius 2 → 5 taps of 255/5 = 51 on the impulse row, nothing elsewhere
        for (x in 18..22) assertEquals(51, red(out[20 * w + x]))
        assertEquals(0, red(out[20 * w + 17]))
        assertEquals(0, red(out[19 * w + 20]))
        TransitionPixelFx.boxBlurVertical(impulse, out, w, h, 2.5f)
        // fractional radius: 5 full taps + 2 half taps → 255/6
        assertEquals(43, red(out[20 * w + 20]))
        assertEquals(21, red(out[17 * w + 20]))
        assertEquals(red(out[17 * w + 20]), red(out[23 * w + 20]))
        assertEquals(255, alpha(out[0]))
    }

    @Test
    fun downsampleAndUpsampleAverageAndInterpolate() {
        val w = 5
        val h = 3
        val src = IntArray(w * h) { i -> argb(255, (i % w) * 10, (i / w) * 20, 7) }
        val small = IntArray(3 * 2)
        TransitionPixelFx.downsampleBox(src, w, h, 2, 2, small)
        assertEquals(5, red(small[0]))   // x 0,1 → 0,10
        assertEquals(10, green(small[0])) // y 0,1 → 0,20
        assertEquals(40, red(small[2]))   // remainder column x=4 alone
        assertEquals(40, green(small[3])) // remainder row y=2 alone
        assertEquals(7, blue(small[5]))

        val flat = solid(6, argb(255, 33, 66, 99))
        val up = IntArray(40 * 30)
        TransitionPixelFx.upsampleBilinear(flat, 3, 2, up, 40, 30)
        for (c in up) assertEquals(argb(255, 33, 66, 99), c)

        val ramp = IntArray(4) { argb(255, it * 80, 0, 0) }
        val wide = IntArray(16)
        TransitionPixelFx.upsampleHorizontal(ramp, 4, wide, 16, 1)
        for (x in 1 until 16) assertTrue(red(wide[x]) >= red(wide[x - 1]))
        assertEquals(0, red(wide[0]))
        assertEquals(240, red(wide[15]))
    }

    @Test
    fun pixelateReplacesEachBlockByItsAverage() {
        val w = 6
        val h = 4
        val src = IntArray(w * h) { i -> argb(255, (i % w) * 10, 0, 0) }
        val out = IntArray(w * h)
        TransitionPixelFx.pixelate(src, out, w, h, 1)
        assertContentEquals(src, out)
        TransitionPixelFx.pixelate(src, out, w, h, 3)
        assertEquals(10, red(out[0]))   // (0 + 10 + 20) / 3
        assertEquals(10, red(out[3 * w + 2]))
        assertEquals(40, red(out[4]))   // (30 + 40 + 50) / 3
    }

    @Test
    fun everyPixelTransitionStartsOnTheOutgoingAndEndsOnTheIncomingClip() {
        val w = 90
        val h = 160
        val a = testImage(w, h, 0)
        val b = testImage(w, h, 2)
        val out = IntArray(w * h)
        val scratch = TransitionPixelFx.Scratch()
        val kernels: Map<String, (Float) -> Unit> = mapOf(
            "luma" to { p -> TransitionPixelFx.lumaDissolve(a, b, out, w * h, p) },
            "chicote←" to { p -> TransitionPixelFx.whipPan(a, b, out, w, h, p, -1, scratch) },
            "chicote→" to { p -> TransitionPixelFx.whipPan(a, b, out, w, h, p, 1, scratch) },
            "diagonal" to { p -> TransitionPixelFx.diagonalWipe(a, b, out, w, h, p) },
            "queima" to { p -> TransitionPixelFx.filmBurn(a, b, out, w, h, p, scratch) },
            "vazamento" to { p -> TransitionPixelFx.lightLeak(a, b, out, w, h, p, scratch) },
            "pixelizar" to { p -> TransitionPixelFx.pixelateTransition(a, b, out, w, h, p, scratch) },
            "desfoque" to { p -> TransitionPixelFx.blurTransition(a, b, out, w, h, p, scratch) }
        )
        for ((name, run) in kernels) {
            run(0f)
            assertContentEquals(a, out, "$name em 0%")
            run(1f)
            assertContentEquals(b, out, "$name em 100%")
            run(0.5f)
            assertTrue(!out.contentEquals(a) && !out.contentEquals(b), "$name em 50% deve misturar")
            for (c in out) assertEquals(255, alpha(c), "$name preserva opacidade")
        }
    }

    @Test
    fun whipPanBlursAlongRowsOnly() {
        val w = 120
        val h = 40
        // vertical stripes in A, horizontal stripes in B
        val a = IntArray(w * h) { i -> if ((i % w) / 6 % 2 == 0) argb(255, 255, 255, 255) else argb(255, 0, 0, 0) }
        val b = IntArray(w * h) { i -> if ((i / w) / 4 % 2 == 0) argb(255, 255, 0, 0) else argb(255, 0, 0, 255) }
        val out = IntArray(w * h)
        TransitionPixelFx.whipPan(a, b, out, w, h, 0.55f, -1, TransitionPixelFx.Scratch())
        // The incoming horizontal stripes survive a horizontal blur untouched in the middle rows.
        val x = w - 10
        assertEquals(255, red(out[2 * w + x]))
        assertEquals(255, blue(out[6 * w + x]))
        // The outgoing vertical stripes are smeared into grey.
        val left = out[20 * w + 5]
        assertTrue(red(left) in 40..215, "faixas verticais devem borrar: ${red(left)}")
    }

    @Test
    fun filmBurnSwallowsTheWholeFrameAtTheCutForAnyAspect() {
        for ((w, h) in listOf(1080 to 1920, 1920 to 1080, 1000 to 1000)) {
            val gw = TransitionPixelFx.LIGHT_GRID_COLUMNS
            val gh = TransitionPixelFx.lightGridRows(w, h)
            val field = FloatArray(gw * gh)
            val aspect = w.toFloat() / h
            TransitionPixelFx.filmBurnField(gw, gh, aspect, 0f, field)
            assertTrue(field.all { it == 0f })
            TransitionPixelFx.filmBurnField(gw, gh, aspect, 1f, field)
            assertTrue(field.all { it == 0f })
            TransitionPixelFx.filmBurnField(gw, gh, aspect, 0.5f, field)
            assertTrue(field.all { it >= 0.8f }, "queima incompleta no corte em ${w}x$h: ${field.min()}")
            TransitionPixelFx.filmBurnField(gw, gh, aspect, 0.25f, field)
            val burnt = field.count { it > 0.3f }
            assertTrue(burnt in (field.size / 10)..(field.size * 9 / 10), "a frente deve estar no meio do quadro: $burnt/${field.size}")

            TransitionPixelFx.lightLeakField(gw, gh, aspect, 0f, field)
            assertTrue(field.all { it == 0f })
            TransitionPixelFx.lightLeakField(gw, gh, aspect, 0.5f, field)
            assertTrue(field.max() > 0.5f && field.max() <= 1f)
            assertTrue(field.min() < 0.2f, "o vazamento não deve cobrir tudo")
        }
    }

    @Test
    fun addLightFieldAddsSaturatedWarmLightAndKeepsAlpha() {
        val w = 20
        val h = 10
        val src = solid(w * h, argb(200, 100, 100, 100))
        val dst = IntArray(w * h)
        val zero = FloatArray(4 * 3)
        TransitionPixelFx.addLightField(src, dst, w, h, zero, 4, 3, TransitionPixelFx.burnRamp)
        assertContentEquals(src, dst)
        val full = FloatArray(4 * 3) { 1f }
        TransitionPixelFx.addLightField(src, dst, w, h, full, 4, 3, TransitionPixelFx.burnRamp)
        for (c in dst) {
            assertEquals(200, alpha(c))
            assertEquals(255, red(c))
            assertEquals(255, green(c))
            assertTrue(blue(c) > 100)
        }
        // Burn is warm: red leads green, green leads blue through the ramp.
        val mid = TransitionPixelFx.burnRamp[128]
        assertTrue(red(mid) > green(mid) && green(mid) > blue(mid))
    }

    @Test
    fun averageColorAndFlipBackdropFollowTheClips() {
        val w = 50
        val h = 30
        val a = solid(w * h, argb(255, 200, 100, 0))
        val b = solid(w * h, argb(255, 0, 100, 200))
        assertEquals(argb(255, 200, 100, 0), TransitionPixelFx.averageColor(a, w, h))
        val start = TransitionPixelFx.flipBackdropColors(TransitionPixelFx.averageColor(a, w, h), TransitionPixelFx.averageColor(b, w, h), 0f)
        assertClose(argb(255, 100, 50, 0), start[0])
        val end = TransitionPixelFx.flipBackdropColors(TransitionPixelFx.averageColor(a, w, h), TransitionPixelFx.averageColor(b, w, h), 1f)
        assertClose(argb(255, 0, 50, 100), end[0])
        assertTrue(red(start[1]) < red(start[0]))
    }
}
