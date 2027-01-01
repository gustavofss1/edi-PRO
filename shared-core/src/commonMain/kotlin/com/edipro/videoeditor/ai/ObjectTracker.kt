package com.edipro.videoeditor.ai

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Grey-level frame for [ObjectTracker]: luma 0..255, row-major.
 *
 * Tracker coordinates (the public API of [ObjectTracker]) use the edge convention: pixel `i` covers
 * `[i, i+1)`, so a normalised source coordinate `u` is simply `u * width`.
 */
class LumaFrame(val width: Int, val height: Int, val data: FloatArray) {
    init {
        require(width > 0 && height > 0) { "o tamanho do quadro deve ser positivo" }
        require(data.size >= width * height) { "os dados são menores que ${width}x$height" }
    }

    operator fun get(x: Int, y: Int): Float = data[y * width + x]

    /** Bilinear sample at pixel-centre coordinates (pixel `i` is centred on `i`), edges clamped. */
    fun sample(x: Float, y: Float): Float {
        val maxX = width - 1
        val maxY = height - 1
        val cx = if (x < 0f) 0f else if (x > maxX) maxX.toFloat() else x
        val cy = if (y < 0f) 0f else if (y > maxY) maxY.toFloat() else y
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = if (x0 < maxX) x0 + 1 else x0
        val y1 = if (y0 < maxY) y0 + 1 else y0
        val fx = cx - x0
        val fy = cy - y0
        val r0 = y0 * width
        val r1 = y1 * width
        val top = data[r0 + x0] + (data[r0 + x1] - data[r0 + x0]) * fx
        val bottom = data[r1 + x0] + (data[r1 + x1] - data[r1 + x0]) * fx
        return top + (bottom - top) * fy
    }

    companion object {
        /** Rec.601 luma of a row-major `0xAARRGGBB` frame. */
        fun fromArgb(argb: IntArray, width: Int, height: Int): LumaFrame {
            require(argb.size >= width * height) { "o quadro ARGB é menor que ${width}x$height" }
            val out = FloatArray(width * height)
            for (i in 0 until width * height) {
                val p = argb[i]
                out[i] = 0.299f * ((p ushr 16) and 0xFF) + 0.587f * ((p ushr 8) and 0xFF) + 0.114f * (p and 0xFF)
            }
            return LumaFrame(width, height, out)
        }
    }
}

/**
 * Tuning of [ObjectTracker]. Defaults suit 320..720 px analysis frames at 10..30 fps.
 */
data class ObjectTrackerParams(
    /** Points per side of the grid tracked inside the box (grid² points). */
    val gridSize: Int = 10,
    /** Lucas-Kanade window half size (window = 2r+1 square) at every pyramid level. */
    val windowRadius: Int = 5,
    /** Maximum pyramid levels (fewer are used for small frames or objects). */
    val maxPyramidLevels: Int = 4,
    val maxIterations: Int = 20,
    /** Stop iterating when the update is below this many pixels. */
    val epsilonPx: Float = 0.01f,
    /** Minimum eigenvalue of the structure tensor per window pixel ((grey/px)²); below it a point is untrackable. */
    val minEigenvalue: Float = 1.0f,
    /** The frame is "lost" when the median forward-backward error exceeds max(this, [fbFailFraction] × size). */
    val fbFailPx: Float = 2.5f,
    val fbFailFraction: Float = 0.06f,
    /** Side of the square grey template used to validate and re-detect the object. */
    val templateSize: Int = 24,
    /** A tracked box whose template correlation falls below this is considered lost. */
    val validateNcc: Float = 0.6f,
    /** Minimum template correlation to accept a re-detection... */
    val redetectNcc: Float = 0.78f,
    /** ...and its lead over the best other place (unless it is above 0.92), so a look-alike is not picked. */
    val redetectMargin: Float = 0.07f,
    /** Correlation a re-detection candidate loses per object size of distance beyond one size from the last position. */
    val redetectDistancePenalty: Float = 0.04f,
    /** Re-detection search radius in object sizes, growing by [searchGrowth] sizes per lost frame. */
    val searchRadius: Float = 2.5f,
    val searchGrowth: Float = 0.5f,
    val maxSearchRadius: Float = 6f,
    /** Largest per-frame scale change and rotation the tracker accepts. */
    val maxScaleStep: Float = 1.25f,
    val maxRotationStepDeg: Float = 25f,
    /** Estimate the in-plane rotation of the object (otherwise the angle stays at 0). */
    val estimateRotation: Boolean = true
)

/**
 * One tracked frame, in edge-convention pixel coordinates of the frame: box centre, box side [size],
 * in-plane [angleDeg] (clockwise, relative to the start), [confidence] 0..1. When [lost] is true the box
 * is the last known one (held) and [confidence] is 0.
 */
data class ObjectTrackResult(
    val cx: Float,
    val cy: Float,
    val size: Float,
    val angleDeg: Float,
    val confidence: Float,
    val lost: Boolean,
    /** True on the frame where the object was found again by the template search after being lost. */
    val redetected: Boolean = false
)

/**
 * Generic single-object tracker on grey frames, pure Kotlin:
 *
 * - pyramidal Lucas-Kanade "median flow" on a grid of points inside the box, each point tracked forward and
 *   backward; points with a forward-backward error above the median or a patch correlation (NCC) below the
 *   median are dropped;
 * - robust similarity update: median scale and rotation from point pairs, median centre vote;
 * - the new box is validated against the start template and an adaptive template (NCC), and its size is pulled
 *   gently toward the size the start template prefers (the similarity update alone lets scale errors persist);
 * - when the object is lost (occlusion, blur, leaving the frame) the box is held with confidence 0 and a
 *   coarse-to-fine template search around the last position (radius growing while lost) re-detects it; a
 *   candidate is accepted only with a high correlation, a clear lead over any other place and a similar
 *   contrast, with a penalty growing with its distance from the last position, so look-alikes are not taken.
 *
 * Usage: [start] on the seed frame, then [update] with consecutive frames (forward or backward in time).
 * Not thread-safe; one instance per tracking pass.
 */
class ObjectTracker(val params: ObjectTrackerParams = ObjectTrackerParams()) {

    private class Level(val img: LumaFrame, val gx: FloatArray, val gy: FloatArray)

    private var prevPyr: List<Level> = emptyList()
    private var started = false

    // State in pixel-centre coordinates of level 0.
    private var cx = 0f
    private var cy = 0f
    private var size = 1f
    private var angle = 0f // radians
    private var velX = 0f
    private var velY = 0f
    private var lost = false
    private var lostFrames = 0
    private var frameW = 0
    private var frameH = 0

    private var template0 = FloatArray(0)
    private var templateA = FloatArray(0)
    private var template0Size = 1f

    val isStarted: Boolean get() = started
    val isLost: Boolean get() = lost

    /**
     * Starts tracking the square box centred on ([cx], [cy]) with side [size] (edge-convention pixels).
     */
    fun start(frame: LumaFrame, cx: Float, cy: Float, size: Float) {
        frameW = frame.width
        frameH = frame.height
        val minSide = min(frame.width, frame.height).toFloat()
        this.size = size.coerceIn(8f, max(8f, minSide))
        this.cx = (cx - 0.5f).coerceIn(0f, (frame.width - 1).toFloat())
        this.cy = (cy - 0.5f).coerceIn(0f, (frame.height - 1).toFloat())
        angle = 0f
        velX = 0f
        velY = 0f
        lost = false
        lostFrames = 0
        prevPyr = buildPyramid(frame, levelsFor(frame, this.size))
        val t = params.templateSize
        template0 = FloatArray(t * t)
        sampleTemplate(prevPyr, this.cx, this.cy, this.size, angle, template0)
        templateA = template0.copyOf()
        template0Size = this.size
        started = true
    }

    /** Tracks the object into the next frame (must have the size of the start frame). */
    fun update(frame: LumaFrame): ObjectTrackResult {
        check(started) { "chame start() antes de update()" }
        require(frame.width == frameW && frame.height == frameH) { "todos os quadros devem ter ${frameW}x$frameH" }
        val levels = levelsFor(frame, size)
        val curPyr = buildPyramid(frame, levels)
        if (prevPyr.size != curPyr.size) {
            prevPyr = buildPyramid(prevPyr[0].img, curPyr.size)
        }
        var result: ObjectTrackResult? = null
        if (!lost) {
            result = trackStep(prevPyr, curPyr)
        }
        if (result == null) {
            // Lost now or before: hold the box and look for the object around its last position.
            lost = true
            lostFrames++
            velX *= 0.5f
            velY *= 0.5f
            // Search every frame at first, then less often during a long loss (the search is the costly part).
            val search = lostFrames <= 8 || (lostFrames <= 24 && lostFrames % 2 == 0) || lostFrames % 4 == 0
            val found = if (search) redetect(curPyr) else null
            result = if (found != null) {
                lost = false
                lostFrames = 0
                found
            } else {
                ObjectTrackResult(cx + 0.5f, cy + 0.5f, size, (angle * 180.0 / PI).toFloat(), 0f, lost = true)
            }
        }
        prevPyr = curPyr
        return result
    }

    // ------------------------------------------------------------------------------------------------

    private fun levelsFor(frame: LumaFrame, objSize: Float): Int {
        var levels = 1
        var s = objSize
        var minDim = min(frame.width, frame.height).toFloat()
        while (levels < params.maxPyramidLevels && s / 2f >= 12f && minDim / 2f >= 24f) {
            levels++
            s /= 2f
            minDim /= 2f
        }
        return levels
    }

    private fun buildPyramid(frame: LumaFrame, levels: Int): List<Level> {
        val out = ArrayList<Level>(levels)
        var img = frame
        for (l in 0 until levels) {
            if (l > 0) img = downsample(img)
            val (gx, gy) = gradients(img)
            out.add(Level(img, gx, gy))
        }
        return out
    }

    /** 5-tap binomial blur and decimation: level pixel i is centred on source pixel 2i. */
    private fun downsample(src: LumaFrame): LumaFrame {
        val w = src.width
        val h = src.height
        val w2 = (w + 1) / 2
        val h2 = (h + 1) / 2
        val tmp = FloatArray(w2 * h)
        for (y in 0 until h) {
            val row = y * w
            for (x2 in 0 until w2) {
                val x = 2 * x2
                val a = src.data[row + clampI(x - 2, w)]
                val b = src.data[row + clampI(x - 1, w)]
                val c = src.data[row + x.coerceAtMost(w - 1)]
                val d = src.data[row + clampI(x + 1, w)]
                val e = src.data[row + clampI(x + 2, w)]
                tmp[y * w2 + x2] = (a + 4f * b + 6f * c + 4f * d + e) * (1f / 16f)
            }
        }
        val out = FloatArray(w2 * h2)
        for (y2 in 0 until h2) {
            val y = 2 * y2
            val r0 = clampI(y - 2, h) * w2
            val r1 = clampI(y - 1, h) * w2
            val r2 = y.coerceAtMost(h - 1) * w2
            val r3 = clampI(y + 1, h) * w2
            val r4 = clampI(y + 2, h) * w2
            for (x2 in 0 until w2) {
                out[y2 * w2 + x2] = (tmp[r0 + x2] + 4f * tmp[r1 + x2] + 6f * tmp[r2 + x2] + 4f * tmp[r3 + x2] + tmp[r4 + x2]) * (1f / 16f)
            }
        }
        return LumaFrame(w2, h2, out)
    }

    private fun clampI(v: Int, n: Int): Int = if (v < 0) 0 else if (v >= n) n - 1 else v

    /** Scharr derivatives (normalised to grey levels per pixel). */
    private fun gradients(img: LumaFrame): Pair<FloatArray, FloatArray> {
        val w = img.width
        val h = img.height
        val d = img.data
        val gx = FloatArray(w * h)
        val gy = FloatArray(w * h)
        for (y in 0 until h) {
            val ym = clampI(y - 1, h) * w
            val y0 = y * w
            val yp = clampI(y + 1, h) * w
            for (x in 0 until w) {
                val xm = clampI(x - 1, w)
                val xp = clampI(x + 1, w)
                gx[y0 + x] = (3f * (d[ym + xp] - d[ym + xm]) + 10f * (d[y0 + xp] - d[y0 + xm]) + 3f * (d[yp + xp] - d[yp + xm])) * (1f / 32f)
                gy[y0 + x] = (3f * (d[yp + xm] - d[ym + xm]) + 10f * (d[yp + x] - d[ym + x]) + 3f * (d[yp + xp] - d[ym + xp])) * (1f / 32f)
            }
        }
        return Pair(gx, gy)
    }

    private fun sampleArr(arr: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val maxX = w - 1
        val maxY = h - 1
        val cx = if (x < 0f) 0f else if (x > maxX) maxX.toFloat() else x
        val cy = if (y < 0f) 0f else if (y > maxY) maxY.toFloat() else y
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = if (x0 < maxX) x0 + 1 else x0
        val y1 = if (y0 < maxY) y0 + 1 else y0
        val fx = cx - x0
        val fy = cy - y0
        val r0 = y0 * w
        val r1 = y1 * w
        val top = arr[r0 + x0] + (arr[r0 + x1] - arr[r0 + x0]) * fx
        val bottom = arr[r1 + x0] + (arr[r1 + x1] - arr[r1 + x0]) * fx
        return top + (bottom - top) * fy
    }

    // Scratch buffers for the LK window.
    private val winN get() = (2 * params.windowRadius + 1).let { it * it }
    private var winI = FloatArray(0)
    private var winGx = FloatArray(0)
    private var winGy = FloatArray(0)

    private fun ensureWin() {
        val n = winN
        if (winI.size != n) {
            winI = FloatArray(n)
            winGx = FloatArray(n)
            winGy = FloatArray(n)
        }
    }

    /**
     * Pyramidal LK for one point from [from] to [to] (pixel-centre coordinates of level 0), starting from the
     * displacement guess ([guessX], [guessY]). Returns the tracked position or null.
     */
    private fun lkTrack(from: List<Level>, to: List<Level>, px: Float, py: Float, guessX: Float, guessY: Float, out: FloatArray): Boolean {
        ensureWin()
        val r = params.windowRadius
        val top = from.size - 1
        var scaleL = (1 shl top).toFloat()
        var gX = guessX / scaleL
        var gY = guessY / scaleL
        for (l in top downTo 0) {
            val a = from[l]
            val b = to[l]
            val w = a.img.width
            val h = a.img.height
            val lx = px / scaleL
            val ly = py / scaleL
            if (lx < -r || ly < -r || lx > w - 1 + r || ly > h - 1 + r) return false
            var gxx = 0.0
            var gxy = 0.0
            var gyy = 0.0
            var k = 0
            for (j in -r..r) {
                for (i in -r..r) {
                    val sx = lx + i
                    val sy = ly + j
                    val iv = a.img.sample(sx, sy)
                    val dx = sampleArr(a.gx, w, h, sx, sy)
                    val dy = sampleArr(a.gy, w, h, sx, sy)
                    winI[k] = iv
                    winGx[k] = dx
                    winGy[k] = dy
                    gxx += dx * dx
                    gxy += dx * dy
                    gyy += dy * dy
                    k++
                }
            }
            val n = k.toDouble()
            val det = gxx * gyy - gxy * gxy
            val minEig = ((gxx + gyy) - sqrt((gxx - gyy) * (gxx - gyy) + 4.0 * gxy * gxy)) / 2.0 / n
            if (minEig < params.minEigenvalue || det <= 1e-9) return false
            var vx = 0.0
            var vy = 0.0
            val bw = b.img.width
            val bh = b.img.height
            for (iter in 0 until params.maxIterations) {
                val tx = lx + gX + vx.toFloat()
                val ty = ly + gY + vy.toFloat()
                if (tx < -r || ty < -r || tx > bw - 1 + r || ty > bh - 1 + r) return false
                var bx = 0.0
                var by = 0.0
                k = 0
                for (j in -r..r) {
                    for (i in -r..r) {
                        val diff = winI[k] - b.img.sample(tx + i, ty + j)
                        bx += diff * winGx[k]
                        by += diff * winGy[k]
                        k++
                    }
                }
                val ex = (gyy * bx - gxy * by) / det
                val ey = (gxx * by - gxy * bx) / det
                vx += ex
                vy += ey
                if (ex * ex + ey * ey < params.epsilonPx.toDouble() * params.epsilonPx) break
            }
            if (vx.isNaN() || vy.isNaN()) return false
            if (l > 0) {
                gX = 2f * (gX + vx.toFloat())
                gY = 2f * (gY + vy.toFloat())
                scaleL /= 2f
            } else {
                gX += vx.toFloat()
                gY += vy.toFloat()
            }
        }
        out[0] = px + gX
        out[1] = py + gY
        return out[0] >= 0f && out[1] >= 0f && out[0] <= frameW - 1f && out[1] <= frameH - 1f
    }

    /** Zero-mean normalised cross-correlation of two (2r+1)² patches at level 0. */
    private fun patchNcc(a: LumaFrame, ax: Float, ay: Float, b: LumaFrame, bx: Float, by: Float, r: Int): Float {
        var sa = 0.0
        var sb = 0.0
        var saa = 0.0
        var sbb = 0.0
        var sab = 0.0
        var n = 0
        for (j in -r..r) {
            for (i in -r..r) {
                val va = a.sample(ax + i, ay + j).toDouble()
                val vb = b.sample(bx + i, by + j).toDouble()
                sa += va
                sb += vb
                saa += va * va
                sbb += vb * vb
                sab += va * vb
                n++
            }
        }
        val cov = sab - sa * sb / n
        val va = saa - sa * sa / n
        val vb = sbb - sb * sb / n
        val den = sqrt(max(va, 0.0) * max(vb, 0.0))
        return if (den < 1e-6) 0f else (cov / den).toFloat()
    }

    private fun median(values: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        val copy = values.copyOf(count)
        copy.sort()
        return if (count % 2 == 1) copy[count / 2] else (copy[count / 2 - 1] + copy[count / 2]) / 2f
    }

    /** One median-flow step; null when the object is lost in this frame. */
    private fun trackStep(prev: List<Level>, cur: List<Level>): ObjectTrackResult? {
        val g = params.gridSize.coerceAtLeast(3)
        val n = g * g
        val p0x = FloatArray(n)
        val p0y = FloatArray(n)
        val p1x = FloatArray(n)
        val p1y = FloatArray(n)
        val fb = FloatArray(n)
        val ncc = FloatArray(n)
        val valid = BooleanArray(n)
        val ca = cos(angle)
        val sa = sin(angle)
        val span = size * 0.9f
        val tmp = FloatArray(2)
        val back = FloatArray(2)
        var validCount = 0
        for (gy in 0 until g) {
            for (gx in 0 until g) {
                val idx = gy * g + gx
                val ox = ((gx + 0.5f) / g - 0.5f) * span
                val oy = ((gy + 0.5f) / g - 0.5f) * span
                val x = cx + ox * ca - oy * sa
                val y = cy + ox * sa + oy * ca
                p0x[idx] = x
                p0y[idx] = y
                if (x < 0f || y < 0f || x > frameW - 1f || y > frameH - 1f) continue
                if (!lkTrack(prev, cur, x, y, velX, velY, tmp)) continue
                val qx = tmp[0]
                val qy = tmp[1]
                if (!lkTrack(cur, prev, qx, qy, x - qx, y - qy, back)) continue
                p1x[idx] = qx
                p1y[idx] = qy
                fb[idx] = hypot(back[0] - x, back[1] - y)
                ncc[idx] = patchNcc(prev[0].img, x, y, cur[0].img, qx, qy, 4)
                valid[idx] = true
                validCount++
            }
        }
        if (validCount < 4) return null
        val fbVals = FloatArray(validCount)
        val nccVals = FloatArray(validCount)
        var k = 0
        for (i in 0 until n) if (valid[i]) {
            fbVals[k] = fb[i]
            nccVals[k] = ncc[i]
            k++
        }
        val medFb = median(fbVals, validCount)
        val medNcc = median(nccVals, validCount)
        val fbFail = max(params.fbFailPx, params.fbFailFraction * size)
        if (medFb > fbFail) return null
        val kept = IntArray(n)
        var keptCount = 0
        for (i in 0 until n) {
            if (valid[i] && fb[i] <= medFb + 1e-6f && ncc[i] >= medNcc - 1e-6f) {
                kept[keptCount++] = i
            }
        }
        if (keptCount < 3) return null

        // Robust scale and rotation from point pairs.
        val maxPairs = keptCount * (keptCount - 1) / 2
        val ratios = FloatArray(maxPairs)
        val rots = FloatArray(maxPairs)
        var pairCount = 0
        val minDist = size * 0.15f
        for (a in 0 until keptCount) {
            val ia = kept[a]
            for (b in a + 1 until keptCount) {
                val ib = kept[b]
                val dx0 = p0x[ib] - p0x[ia]
                val dy0 = p0y[ib] - p0y[ia]
                val d0 = hypot(dx0, dy0)
                if (d0 < minDist) continue
                val dx1 = p1x[ib] - p1x[ia]
                val dy1 = p1y[ib] - p1y[ia]
                ratios[pairCount] = hypot(dx1, dy1) / d0
                var dr = atan2(dy1, dx1) - atan2(dy0, dx0)
                while (dr > PI) dr -= (2 * PI).toFloat()
                while (dr < -PI) dr += (2 * PI).toFloat()
                rots[pairCount] = dr
                pairCount++
            }
        }
        var scale = if (pairCount > 0) median(ratios, pairCount) else 1f
        scale = scale.coerceIn(1f / params.maxScaleStep, params.maxScaleStep)
        val maxRot = (params.maxRotationStepDeg * PI / 180.0).toFloat()
        val rot = if (params.estimateRotation && pairCount > 0) median(rots, pairCount).coerceIn(-maxRot, maxRot) else 0f

        // Centre votes: each kept point predicts the new centre through the similarity (scale, rot).
        val cr = cos(rot)
        val sr = sin(rot)
        val votesX = FloatArray(keptCount)
        val votesY = FloatArray(keptCount)
        var dxs = 0f
        var dys = 0f
        for (a in 0 until keptCount) {
            val i = kept[a]
            val rx = p0x[i] - cx
            val ry = p0y[i] - cy
            votesX[a] = p1x[i] - scale * (rx * cr - ry * sr)
            votesY[a] = p1y[i] - scale * (rx * sr + ry * cr)
            dxs += p1x[i] - p0x[i]
            dys += p1y[i] - p0y[i]
        }
        val newCx = median(votesX, keptCount)
        val newCy = median(votesY, keptCount)
        val minSide = min(frameW, frameH).toFloat()
        val newSize = (size * scale).coerceIn(8f, max(8f, minSide))
        val newAngle = angle + rot

        // Validate the new box against the templates.
        val t = params.templateSize
        val patch = FloatArray(t * t)
        sampleTemplate(cur, newCx, newCy, newSize, newAngle, patch)
        val ncc0 = ncc(patch, template0)
        val nccA = ncc(patch, templateA)
        val nccT = max(ncc0, nccA)
        if (nccT < params.validateNcc) return null

        // The similarity update only measures relative scale, so a wrong size (after a re-detection next to an
        // occluder, or accumulated drift) would persist: pull it gently toward the size the start template prefers.
        // Only the inner part of the box is compared, so the background around the object does not bias the size.
        var correctedSize = newSize
        if (ncc0 > 0.6f) {
            val lv = patchLevel(cur, newSize, t)
            val centre = nccInner(patch, template0, t)
            sampleTemplate(cur, newCx, newCy, newSize * SIZE_PROBE, newAngle, probe(t), lv)
            val nUp = nccInner(probeBuf, template0, t)
            sampleTemplate(cur, newCx, newCy, newSize / SIZE_PROBE, newAngle, probeBuf, lv)
            val nDown = nccInner(probeBuf, template0, t)
            if (nUp > centre + SIZE_PROBE_MARGIN && nUp >= nDown) correctedSize = newSize * SIZE_NUDGE
            else if (nDown > centre + SIZE_PROBE_MARGIN) correctedSize = newSize / SIZE_NUDGE
        }

        velX = newCx - cx
        velY = newCy - cy
        cx = newCx
        cy = newCy
        size = correctedSize.coerceIn(8f, max(8f, minSide))
        angle = newAngle
        // Adapt the second template to slow appearance changes, only on confident frames.
        if (nccT > 0.75f && ncc0 > 0.5f && medFb <= 0.5f * fbFail) {
            for (i in templateA.indices) templateA[i] = 0.88f * templateA[i] + 0.12f * patch[i]
        }
        val keptFrac = keptCount.toFloat() / n
        val fbFactor = (1f - medFb / fbFail).coerceIn(0.2f, 1f)
        val nccFactor = ((nccT - params.validateNcc) / (0.88f - params.validateNcc)).coerceIn(0.05f, 1f)
        val conf = (nccFactor * sqrt((keptFrac / 0.3f).coerceIn(0f, 1f)) * (0.6f + 0.4f * fbFactor)).coerceIn(0.05f, 1f)
        return ObjectTrackResult(cx + 0.5f, cy + 0.5f, size, (angle * 180.0 / PI).toFloat(), conf, lost = false)
    }

    /** Samples the box (pixel-centre level-0 coordinates) into a t×t template, from a pyramid level without aliasing. */
    private fun sampleTemplate(
        pyr: List<Level>, x: Float, y: Float, side: Float, ang: Float, out: FloatArray,
        lv: Int = patchLevel(pyr, side, params.templateSize)
    ) = samplePatch(pyr, x, y, side, ang, params.templateSize, out, lv)

    private var probeBuf = FloatArray(0)

    private fun probe(t: Int): FloatArray {
        if (probeBuf.size != t * t) probeBuf = FloatArray(t * t)
        return probeBuf
    }

    /** NCC of the central region of two t×t templates (a 15 % border left out). */
    private fun nccInner(a: FloatArray, b: FloatArray, t: Int): Float {
        val m = (t * 0.15f).toInt()
        var sa = 0.0
        var sb = 0.0
        var n = 0
        for (y in m until t - m) for (x in m until t - m) {
            sa += a[y * t + x]
            sb += b[y * t + x]
            n++
        }
        if (n == 0) return 0f
        val ma = sa / n
        val mb = sb / n
        var cov = 0.0
        var va = 0.0
        var vb = 0.0
        for (y in m until t - m) for (x in m until t - m) {
            val da = a[y * t + x] - ma
            val db = b[y * t + x] - mb
            cov += da * db
            va += da * da
            vb += db * db
        }
        val den = sqrt(va * vb)
        return if (den < 1e-6) 0f else (cov / den).toFloat()
    }

    private fun ncc(a: FloatArray, b: FloatArray): Float {
        val n = min(a.size, b.size)
        if (n == 0) return 0f
        var sa = 0.0
        var sb = 0.0
        for (i in 0 until n) {
            sa += a[i]
            sb += b[i]
        }
        val ma = sa / n
        val mb = sb / n
        var cov = 0.0
        var va = 0.0
        var vb = 0.0
        for (i in 0 until n) {
            val da = a[i] - ma
            val db = b[i] - mb
            cov += da * db
            va += da * da
            vb += db * db
        }
        val den = sqrt(va * vb)
        return if (den < 1e-6) 0f else (cov / den).toFloat()
    }

    /** Coarsest pyramid level on which a box of [side] px still spans at least [n] pixels (no aliasing, least blur). */
    private fun patchLevel(pyr: List<Level>, side: Float, n: Int): Int {
        var lv = 0
        while (lv + 1 < pyr.size && side / (1 shl (lv + 1)) >= n) lv++
        return lv
    }

    /** Samples a [n]×[n] patch of the box (level-0 pixel-centre coordinates) from pyramid level [lv]. */
    private fun samplePatch(
        pyr: List<Level>, x: Float, y: Float, side: Float, ang: Float, n: Int, out: FloatArray,
        lv: Int = patchLevel(pyr, side, n)
    ) {
        val sc = (1 shl lv).toFloat()
        val img = pyr[lv].img
        val c = cos(ang)
        val s = sin(ang)
        val lx = x / sc
        val ly = y / sc
        val ls = side / sc
        for (ty in 0 until n) {
            val oy = ((ty + 0.5f) / n - 0.5f) * ls
            for (tx in 0 until n) {
                val ox = ((tx + 0.5f) / n - 0.5f) * ls
                out[ty * n + tx] = img.sample(lx + ox * c - oy * s, ly + ox * s + oy * c)
            }
        }
    }

    /** 2×2 box average of a t×t template. */
    private fun halfTemplate(src: FloatArray, t: Int): FloatArray {
        val h = t / 2
        val out = FloatArray(h * h)
        for (y in 0 until h) for (x in 0 until h) {
            val i = (2 * y) * t + 2 * x
            out[y * h + x] = (src[i] + src[i + 1] + src[i + t] + src[i + t + 1]) * 0.25f
        }
        return out
    }

    private fun stdDev(a: FloatArray): Double {
        var s = 0.0
        var ss = 0.0
        for (v in a) {
            s += v
            ss += v.toDouble() * v
        }
        val n = a.size.coerceAtLeast(1)
        return sqrt(max(0.0, ss / n - (s / n) * (s / n)))
    }

    private class Candidate(var x: Float, var y: Float, var side: Float, var score: Float)

    /**
     * Re-detection while lost: a coarse template search (half-resolution templates, one coarse template pixel steps,
     * three scales) inside a radius growing with the lost time, the best distinct peaks refined at full resolution,
     * then acceptance only for a clear winner: correlation >= [ObjectTrackerParams.redetectNcc], a margin over the
     * best other place (or a very high score) and a similar contrast. Null when the object is not found.
     */
    private fun redetect(pyr: List<Level>): ObjectTrackResult? {
        val t = params.templateSize
        val th = t / 2
        val radius = min(params.maxSearchRadius, params.searchRadius + params.searchGrowth * (lostFrames - 1)) * size
        val coarse0 = halfTemplate(template0, t)
        val coarseA = halfTemplate(templateA, t)
        val patchC = FloatArray(th * th)
        val step = max(1f, size / th)
        val steps = (radius / step).toInt().coerceAtLeast(1)
        val found = ArrayList<Candidate>()
        for (scale in REDETECT_SCALES) {
            val side = size * scale
            for (jy in -steps..steps) {
                val y = cy + jy * step
                if (y < 0f || y > frameH - 1f) continue
                for (jx in -steps..steps) {
                    if (jx * jx + jy * jy > steps * steps) continue
                    val x = cx + jx * step
                    if (x < 0f || x > frameW - 1f) continue
                    samplePatch(pyr, x, y, side, angle, th, patchC)
                    val v = max(ncc(patchC, coarse0), ncc(patchC, coarseA))
                    if (v > 0.3f) found.add(Candidate(x, y, side, v))
                }
            }
        }
        if (found.isEmpty()) return null
        found.sortByDescending { it.score }
        // Distinct peaks (non-maximum suppression), then full-resolution refinement of each.
        val minSep = size * 0.5f
        val peaks = ArrayList<Candidate>()
        for (c in found) {
            if (peaks.size >= REDETECT_PEAKS) break
            if (peaks.none { hypot(it.x - c.x, it.y - c.y) < minSep }) peaks.add(c)
        }
        val patch = FloatArray(t * t)
        fun fullScore(x: Float, y: Float, side: Float): Float {
            samplePatch(pyr, x, y, side, angle, t, patch)
            return max(ncc(patch, template0), ncc(patch, templateA))
        }
        for (p in peaks) {
            p.score = fullScore(p.x, p.y, p.side)
            var fine = step
            while (fine >= 0.5f) {
                var improved = true
                var guard = 0
                while (improved && guard < 12) {
                    improved = false
                    guard++
                    for ((ddx, ddy) in REFINE_OFFSETS) {
                        val x = p.x + ddx * fine
                        val y = p.y + ddy * fine
                        if (x < 0f || y < 0f || x > frameW - 1f || y > frameH - 1f) continue
                        val v = fullScore(x, y, p.side)
                        if (v > p.score + 1e-5f) {
                            p.score = v
                            p.x = x
                            p.y = y
                            improved = true
                        }
                    }
                }
                fine /= 2f
            }
            for (f in floatArrayOf(0.95f, 1.05f)) {
                val v = fullScore(p.x, p.y, p.side * f)
                if (v > p.score + 1e-5f) {
                    p.score = v
                    p.side *= f
                }
            }
        }
        // Spatial prior: beyond one object size from the last known position, a candidate must correlate better.
        for (p in peaks) {
            val dist = hypot(p.x - cx, p.y - cy) / size
            p.score -= params.redetectDistancePenalty * max(0f, dist - 1f)
        }
        peaks.sortByDescending { it.score }
        val best = peaks[0]
        val second = peaks.drop(1).firstOrNull { hypot(it.x - best.x, it.y - best.y) >= minSep }?.score ?: -1f
        if (best.score < params.redetectNcc) return null
        if (best.score - second < params.redetectMargin && best.score < 0.92f) return null
        samplePatch(pyr, best.x, best.y, best.side, angle, t, patch)
        val contrast = stdDev(patch) / stdDev(template0).coerceAtLeast(1e-3)
        if (contrast < 0.5 || contrast > 2.0) return null
        cx = best.x
        cy = best.y
        size = best.side.coerceIn(8f, max(8f, min(frameW, frameH).toFloat()))
        velX = 0f
        velY = 0f
        val conf = ((best.score - params.redetectNcc) / (0.95f - params.redetectNcc)).coerceIn(0.1f, 1f) * 0.8f
        return ObjectTrackResult(cx + 0.5f, cy + 0.5f, size, (angle * 180.0 / PI).toFloat(), conf, lost = false, redetected = true)
    }

    private companion object {
        val REFINE_OFFSETS: List<Pair<Int, Int>> = listOf(
            -1 to 0, 1 to 0, 0 to -1, 0 to 1, -1 to -1, 1 to -1, -1 to 1, 1 to 1
        )
        val REDETECT_SCALES = floatArrayOf(0.85f, 1f, 1f / 0.85f)
        const val REDETECT_PEAKS = 6
        const val SIZE_PROBE = 1.04f
        const val SIZE_PROBE_MARGIN = 0.004f
        const val SIZE_NUDGE = 1.01f
    }
}
