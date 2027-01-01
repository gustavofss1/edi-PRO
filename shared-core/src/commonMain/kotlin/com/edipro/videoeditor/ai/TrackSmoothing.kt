package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * One raw tracking result, in pixels of the analysed source frame (edge convention): object centre ([x], [y]),
 * object size [size] (box side or hand size), [angleDeg] (screen convention), [confidence] 0..1. [lost] samples
 * carry no measurement (the tracker held its last box).
 */
data class RawTrackSample(
    val sourceTimeMs: Long,
    val x: Float,
    val y: Float,
    val size: Float,
    val angleDeg: Float = 0f,
    val confidence: Float = 1f,
    val lost: Boolean = false
)

/**
 * Tuning of [TrackSmoothing]. The smoother acts like a zero-phase low-pass filter whose cutoff is about
 * `(acceleration² / (noise² · frameInterval))^(1/4)` rad/s: with the defaults, about 5 Hz for the position at 30 fps
 * (hand waves and fast moves pass, tracker jitter goes), about 3 Hz for the size and 5 Hz for the angle.
 */
data class TrackSmoothingParams(
    /** Samples below this confidence (or lost) are treated as gaps and bridged. */
    val minConfidence: Float = 0.12f,
    /** Position measurement noise at confidence 1: max(px, fraction × object size). */
    val positionNoisePx: Float = 0.8f,
    val positionNoiseFraction: Float = 0.008f,
    /** Random-walk acceleration of the position, in frame short sides per s² (higher = less smoothing). */
    val positionAcceleration: Float = 0.45f,
    /** Log-size measurement noise at confidence 1 and acceleration (1/s²). */
    val logSizeNoise: Float = 0.025f,
    val logSizeAcceleration: Float = 2f,
    /** Angle measurement noise (deg) at confidence 1 and acceleration (deg/s²). */
    val angleNoiseDeg: Float = 1.5f,
    val angleAccelerationDeg: Float = 300f,
    /** Below this confidence a sample that jumps more than [outlierSigma] from the prediction is dropped. */
    val outlierConfidence: Float = 0.6f,
    val outlierSigma: Float = 4f
)

/**
 * Builds the final track of a tracking job: merges the backward and forward passes started at the clicked (seed)
 * frame into one time-ordered list, then smooths it with a Rauch-Tung-Striebel smoother (constant-velocity Kalman
 * filter forward, smoothing pass backward: no lag) on x, y, log size and unwrapped angle. Low-confidence samples
 * get a larger measurement noise, implausible low-confidence jumps are rejected, gaps (lost / occluded frames) are
 * bridged, and the ends are held instead of extrapolated.
 */
object TrackSmoothing {

    /** Highest confidence a track point other than the clicked (seed) one gets in [buildTrackData]. */
    const val NON_SEED_MAX_CONFIDENCE = 0.999f

    /** A merged track: samples sorted by time and the index of the seed (clicked) sample. */
    class MergedTrack(val samples: List<RawTrackSample>, val seedIndex: Int)

    /**
     * Merges [backward] (in tracking order: times decreasing from the seed) and [forward] (times increasing) around
     * [seed]. Duplicate times keep the seed, otherwise the more confident sample.
     */
    fun merge(seed: RawTrackSample, backward: List<RawTrackSample>, forward: List<RawTrackSample>): MergedTrack {
        val all = ArrayList<Pair<RawTrackSample, Boolean>>(backward.size + forward.size + 1)
        for (s in backward) all.add(s to false)
        all.add(seed to true)
        for (s in forward) all.add(s to false)
        all.sortWith(compareBy<Pair<RawTrackSample, Boolean>> { it.first.sourceTimeMs }.thenBy { if (it.second) 0 else 1 })
        val out = ArrayList<RawTrackSample>(all.size)
        var seedIndex = 0
        var lastIsSeed = false
        for ((s, isSeed) in all) {
            val prev = out.lastOrNull()
            if (prev != null && prev.sourceTimeMs == s.sourceTimeMs) {
                // Sorted with the seed first at equal times: keep it; otherwise keep the more confident sample.
                if (!lastIsSeed && effectiveConfidence(s) > effectiveConfidence(prev)) {
                    out[out.lastIndex] = s
                }
                continue
            }
            out.add(s)
            lastIsSeed = isSeed
            if (isSeed) seedIndex = out.lastIndex
        }
        return MergedTrack(out, seedIndex)
    }

    private fun effectiveConfidence(s: RawTrackSample): Float = if (s.lost) 0f else s.confidence

    /** Zero-lag smoothing of a merged track (same length and times; seed index unchanged). */
    fun smooth(
        track: MergedTrack,
        frameW: Int,
        frameH: Int,
        params: TrackSmoothingParams = TrackSmoothingParams()
    ): MergedTrack {
        val s = track.samples
        val n = s.size
        if (n == 0) return track
        val shortSide = min(frameW, frameH).coerceAtLeast(1).toDouble()
        val valid = BooleanArray(n) { !s[it].lost && s[it].confidence >= params.minConfidence && s[it].size > 0f }
        // The seed is the user's click: always a measurement.
        if (track.seedIndex in 0 until n && s[track.seedIndex].size > 0f) valid[track.seedIndex] = true
        if (valid.none { it }) return track

        val times = DoubleArray(n) { s[it].sourceTimeMs / 1000.0 }
        val conf = DoubleArray(n) { max(s[it].confidence.toDouble(), 0.05) }
        val logSize = DoubleArray(n) { if (s[it].size > 0f) ln(s[it].size.toDouble()) else 0.0 }
        val angle = unwrapDegrees(s, valid)
        val xs = DoubleArray(n) { s[it].x.toDouble() }
        val ys = DoubleArray(n) { s[it].y.toDouble() }

        // Position noise per sample (px), shared by x and y.
        val posR = DoubleArray(n) {
            val base = max(params.positionNoisePx.toDouble(), params.positionNoiseFraction * s[it].size.toDouble())
            val sd = base / conf[it]
            sd * sd
        }
        val posQ = sq(params.positionAcceleration * shortSide)

        // Outlier gate on the 2D position, decided on the forward filter; rejected samples become gaps everywhere.
        gatePositions(times, xs, ys, posR, posQ, valid, conf, params, track.seedIndex)

        val sx = rts(times, xs, posR, posQ, valid)
        val sy = rts(times, ys, posR, posQ, valid)
        val sizeR = DoubleArray(n) { sq(params.logSizeNoise / conf[it]) }
        val sls = rts(times, logSize, sizeR, sq(params.logSizeAcceleration.toDouble()), valid)
        val angR = DoubleArray(n) { sq(params.angleNoiseDeg / conf[it]) }
        val sa = rts(times, angle, angR, sq(params.angleAccelerationDeg.toDouble()), valid)

        // Hold the ends: no extrapolation before the first / after the last measurement.
        val first = valid.indexOfFirst { it }
        val last = valid.indexOfLast { it }
        val out = ArrayList<RawTrackSample>(n)
        for (i in 0 until n) {
            val k = i.coerceIn(first, last)
            out.add(
                RawTrackSample(
                    sourceTimeMs = s[i].sourceTimeMs,
                    x = sx[k].toFloat(),
                    y = sy[k].toFloat(),
                    size = exp(sls[k]).toFloat(),
                    angleDeg = wrap180f(sa[k]),
                    confidence = if (valid[i]) s[i].confidence.coerceIn(0f, 1f) else 0f,
                    lost = !valid[i]
                )
            )
        }
        return MergedTrack(out, track.seedIndex)
    }

    /**
     * Track points for [ParticleTrackData]: x, y normalised to the frame, size as a fraction of its short side.
     */
    fun toTrackPoints(track: MergedTrack, frameW: Int, frameH: Int): List<ParticleTrackPoint> {
        val w = frameW.coerceAtLeast(1).toFloat()
        val h = frameH.coerceAtLeast(1).toFloat()
        val short = min(frameW, frameH).coerceAtLeast(1).toFloat()
        return track.samples.map {
            ParticleTrackPoint(
                sourceTimeMs = it.sourceTimeMs,
                x = it.x / w,
                y = it.y / h,
                size = it.size / short,
                angleDeg = it.angleDeg,
                confidence = it.confidence
            )
        }
    }

    /**
     * Whole pipeline of a tracking job: merge, smooth, normalise. The reference size is the smoothed seed sample's
     * size, so the emitter keeps its size at the clicked frame, and the seed is the only point with a confidence of
     * exactly 1 (the others are capped at [NON_SEED_MAX_CONFIDENCE]): [ParticleTrackResolver.referenceSampleIndex]
     * then finds the seed again even when other samples have the very same size (an object that keeps its size),
     * so the emitter's turn is 0 on the clicked frame.
     */
    fun buildTrackData(
        seed: RawTrackSample,
        backward: List<RawTrackSample>,
        forward: List<RawTrackSample>,
        frameW: Int,
        frameH: Int,
        targetClipId: String,
        targetIsOverlay: Boolean,
        targetUri: String?,
        mode: ParticleTrackMode,
        anchor: ParticleAnchor,
        followScale: Boolean = true,
        followRotation: Boolean = false,
        params: TrackSmoothingParams = TrackSmoothingParams()
    ): ParticleTrackData {
        val merged = merge(seed, backward, forward)
        val smoothed = smooth(merged, frameW, frameH, params)
        val seedIndex = smoothed.seedIndex
        val points = toTrackPoints(smoothed, frameW, frameH).mapIndexed { i, p ->
            when {
                i == seedIndex -> p.copy(confidence = 1f)
                p.confidence > NON_SEED_MAX_CONFIDENCE -> p.copy(confidence = NON_SEED_MAX_CONFIDENCE)
                else -> p
            }
        }
        val short = min(frameW, frameH).coerceAtLeast(1).toFloat()
        val refSize = smoothed.samples.getOrNull(smoothed.seedIndex)?.size?.div(short) ?: (seed.size / short)
        return ParticleTrackData(
            targetClipId = targetClipId,
            targetIsOverlay = targetIsOverlay,
            targetUri = targetUri,
            frameWidth = frameW,
            frameHeight = frameH,
            mode = mode,
            anchor = anchor,
            referenceSize = refSize,
            points = points,
            followScale = followScale,
            followRotation = followRotation
        )
    }

    // ------------------------------------------------------------------------------------------------

    private fun sq(v: Double): Double = v * v
    private fun sq(v: Float): Double = v.toDouble() * v.toDouble()

    /** Wraps to (-180, 180] after the conversion to Float (so rounding cannot land on -180). */
    private fun wrap180f(d: Double): Float {
        var x = d % 360.0
        if (x > 180.0) x -= 360.0
        if (x <= -180.0) x += 360.0
        var f = x.toFloat()
        if (f <= -180f) f += 360f
        if (f > 180f) f -= 360f
        return f
    }

    /** Angles made continuous across ±180° (each valid sample closest to the previous valid one). */
    private fun unwrapDegrees(s: List<RawTrackSample>, valid: BooleanArray): DoubleArray {
        val out = DoubleArray(s.size)
        var prev = Double.NaN
        for (i in s.indices) {
            val a = s[i].angleDeg.toDouble()
            if (prev.isNaN()) {
                out[i] = a
                if (valid[i]) prev = a
                continue
            }
            var d = (a - prev) % 360.0
            if (d > 180.0) d -= 360.0
            if (d < -180.0) d += 360.0
            out[i] = prev + d
            if (valid[i]) prev = out[i]
        }
        return out
    }

    /** Transition and process noise of the constant-velocity model over [dt] seconds. */
    private class Step(val dt: Double, val q: Double) {
        val q11 = q * dt * dt * dt / 3.0
        val q12 = q * dt * dt / 2.0
        val q22 = q * dt
    }

    /**
     * Forward filter on x and y together; a low-confidence sample whose innovation exceeds the gate is marked
     * invalid (the seed never is).
     */
    private fun gatePositions(
        t: DoubleArray,
        xs: DoubleArray,
        ys: DoubleArray,
        r: DoubleArray,
        q: Double,
        valid: BooleanArray,
        conf: DoubleArray,
        params: TrackSmoothingParams,
        seedIndex: Int
    ) {
        val n = t.size
        val first = valid.indexOfFirst { it }
        if (first < 0) return
        var fx = Kf(xs[first], r[first])
        var fy = Kf(ys[first], r[first])
        var lastT = t[first]
        val gate2 = sq(params.outlierSigma.toDouble())
        for (i in first + 1 until n) {
            if (!valid[i]) continue
            val st = Step((t[i] - lastT).coerceAtLeast(1e-3), q)
            // Predict on copies: a rejected sample must leave the filter untouched.
            val cx = fx.copy().also { it.predict(st) }
            val cy = fy.copy().also { it.predict(st) }
            val d2 = sq(xs[i] - cx.x) / (cx.p11 + r[i]) + sq(ys[i] - cy.x) / (cy.p11 + r[i])
            if (i != seedIndex && conf[i] < params.outlierConfidence && d2 > 2.0 * gate2) {
                valid[i] = false
                continue
            }
            cx.update(xs[i], r[i])
            cy.update(ys[i], r[i])
            fx = cx
            fy = cy
            lastT = t[i]
        }
    }

    /** Minimal constant-velocity Kalman filter state for one channel. */
    private class Kf(z0: Double, r0: Double) {
        var x = z0
        var v = 0.0
        var p11 = r0
        var p12 = 0.0
        var p22 = 1e6

        fun copy(): Kf {
            val k = Kf(x, p11)
            k.v = v
            k.p12 = p12
            k.p22 = p22
            return k
        }

        fun predict(st: Step) {
            val dt = st.dt
            x += v * dt
            val n11 = p11 + 2.0 * dt * p12 + dt * dt * p22 + st.q11
            val n12 = p12 + dt * p22 + st.q12
            val n22 = p22 + st.q22
            p11 = n11
            p12 = n12
            p22 = n22
        }

        fun update(z: Double, r: Double) {
            val s = p11 + r
            val k1 = p11 / s
            val k2 = p12 / s
            val innov = z - x
            x += k1 * innov
            v += k2 * innov
            val n11 = (1 - k1) * p11
            val n12 = (1 - k1) * p12
            val n22 = p22 - k2 * p12
            p11 = n11
            p12 = n12
            p22 = n22
        }
    }

    /**
     * Rauch-Tung-Striebel smoother of one channel with a constant-velocity model. Invalid samples are prediction
     * only (gaps are bridged by the backward pass). Returns the smoothed positions (values before the first valid
     * sample are that sample's smoothed value's prediction and are replaced by the caller's end hold).
     */
    private fun rts(t: DoubleArray, z: DoubleArray, r: DoubleArray, q: Double, valid: BooleanArray): DoubleArray {
        val n = t.size
        val out = DoubleArray(n)
        val first = valid.indexOfFirst { it }
        if (first < 0) return z.copyOf()
        // Filtered and predicted states from `first` on.
        val fx = DoubleArray(n)
        val fv = DoubleArray(n)
        val f11 = DoubleArray(n)
        val f12 = DoubleArray(n)
        val f22 = DoubleArray(n)
        val px = DoubleArray(n)
        val pv = DoubleArray(n)
        val p11 = DoubleArray(n)
        val p12 = DoubleArray(n)
        val p22 = DoubleArray(n)
        val dts = DoubleArray(n)
        val kf = Kf(z[first], r[first])
        fx[first] = kf.x
        fv[first] = kf.v
        f11[first] = kf.p11
        f12[first] = kf.p12
        f22[first] = kf.p22
        for (i in first + 1 until n) {
            val dt = (t[i] - t[i - 1]).coerceAtLeast(1e-3)
            dts[i] = dt
            kf.predict(Step(dt, q))
            px[i] = kf.x
            pv[i] = kf.v
            p11[i] = kf.p11
            p12[i] = kf.p12
            p22[i] = kf.p22
            if (valid[i]) kf.update(z[i], r[i])
            fx[i] = kf.x
            fv[i] = kf.v
            f11[i] = kf.p11
            f12[i] = kf.p12
            f22[i] = kf.p22
        }
        // Backward pass.
        var sx = fx[n - 1]
        var sv = fv[n - 1]
        var s11 = f11[n - 1]
        var s12 = f12[n - 1]
        var s22 = f22[n - 1]
        out[n - 1] = sx
        for (i in n - 2 downTo first) {
            val dt = dts[i + 1]
            // C = P_f(i) · Fᵀ · P_p(i+1)⁻¹
            val a11 = f11[i] + dt * f12[i]
            val a12 = f12[i]
            val a21 = f12[i] + dt * f22[i]
            val a22 = f22[i]
            val det = p11[i + 1] * p22[i + 1] - p12[i + 1] * p12[i + 1]
            if (det <= 1e-18) {
                sx = fx[i]
                sv = fv[i]
                s11 = f11[i]
                s12 = f12[i]
                s22 = f22[i]
                out[i] = sx
                continue
            }
            val i11 = p22[i + 1] / det
            val i12 = -p12[i + 1] / det
            val i22 = p11[i + 1] / det
            val c11 = a11 * i11 + a12 * i12
            val c12 = a11 * i12 + a12 * i22
            val c21 = a21 * i11 + a22 * i12
            val c22 = a21 * i12 + a22 * i22
            val dx = sx - px[i + 1]
            val dv = sv - pv[i + 1]
            val nx = fx[i] + c11 * dx + c12 * dv
            val nv = fv[i] + c21 * dx + c22 * dv
            // Smoothed covariance (kept for the recursion's numerical stability).
            val e11 = s11 - p11[i + 1]
            val e12 = s12 - p12[i + 1]
            val e22 = s22 - p22[i + 1]
            val t11 = c11 * e11 + c12 * e12
            val t12 = c11 * e12 + c12 * e22
            val t21 = c21 * e11 + c22 * e12
            val t22 = c21 * e12 + c22 * e22
            s11 = f11[i] + t11 * c11 + t12 * c12
            s12 = f12[i] + t11 * c21 + t12 * c22
            s22 = f22[i] + t21 * c21 + t22 * c22
            sx = nx
            sv = nv
            out[i] = sx
        }
        for (i in 0 until first) out[i] = out[first]
        return out
    }
}
