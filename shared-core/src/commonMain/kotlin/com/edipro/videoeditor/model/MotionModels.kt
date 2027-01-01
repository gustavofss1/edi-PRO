package com.edipro.videoeditor.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class TransitionCategory(val label: String) {
    BASICAS("Básicas"),
    MOVIMENTO("Movimento"),
    ESTILIZADAS("Estilizadas"),
    LUZ_EFEITO("Luz & Efeito")
}

enum class ClipTransitionType(
    val label: String,
    val category: TransitionCategory
) {
    NONE("Nenhuma", TransitionCategory.BASICAS),
    DISSOLVE("Dissolver", TransitionCategory.BASICAS),
    FADE_BLACK("Fade Preto", TransitionCategory.BASICAS),
    FADE_WHITE("Fade Branco", TransitionCategory.BASICAS),
    SLIDE_LEFT("Deslizar ←", TransitionCategory.MOVIMENTO),
    SLIDE_RIGHT("Deslizar →", TransitionCategory.MOVIMENTO),
    SLIDE_UP("Deslizar ↑", TransitionCategory.MOVIMENTO),
    SLIDE_DOWN("Deslizar ↓", TransitionCategory.MOVIMENTO),
    PUSH_LEFT("Empurrar ←", TransitionCategory.MOVIMENTO),
    ZOOM_IN("Zoom In", TransitionCategory.MOVIMENTO),
    ZOOM_OUT("Zoom Out", TransitionCategory.MOVIMENTO),
    SPIN("Giro", TransitionCategory.MOVIMENTO),
    FLASH("Flash", TransitionCategory.ESTILIZADAS),
    GLITCH_RGB("Glitch RGB", TransitionCategory.ESTILIZADAS),
    WIPE_LEFT("Cortina →", TransitionCategory.ESTILIZADAS),
    WIPE_CIRCLE("Íris Circular", TransitionCategory.ESTILIZADAS),
    LUMA_DISSOLVE("Dissolver Luma", TransitionCategory.BASICAS),
    CROSS_ZOOM("Zoom Desfocado", TransitionCategory.MOVIMENTO),
    WHIP_LEFT("Chicote ←", TransitionCategory.MOVIMENTO),
    WHIP_RIGHT("Chicote →", TransitionCategory.MOVIMENTO),
    FLIP_3D("Giro 3D", TransitionCategory.MOVIMENTO),
    WIPE_DIAGONAL("Cortina Diagonal", TransitionCategory.ESTILIZADAS),
    CLOCK_WIPE("Relógio", TransitionCategory.ESTILIZADAS),
    BLINDS("Persianas", TransitionCategory.ESTILIZADAS),
    HEART_IRIS("Íris Coração", TransitionCategory.ESTILIZADAS),
    SPLIT_REVEAL("Abrir ao Meio", TransitionCategory.ESTILIZADAS),
    FILM_BURN("Queima de Filme", TransitionCategory.LUZ_EFEITO),
    LIGHT_LEAK("Vazamento de Luz", TransitionCategory.LUZ_EFEITO),
    PIXELATE("Pixelizar", TransitionCategory.LUZ_EFEITO),
    BLUR_DISSOLVE("Desfoque", TransitionCategory.LUZ_EFEITO),
    SHAKE_CUT("Tremor", TransitionCategory.LUZ_EFEITO)
}

data class ClipTransition(
    val type: ClipTransitionType = ClipTransitionType.NONE,
    val durationMs: Long = 600L
) {
    fun isActive(): Boolean = type != ClipTransitionType.NONE && durationMs >= 100L

    companion object {
        const val MIN_DURATION_MS = 200L
        const val MAX_DURATION_MS = 2000L
    }
}

data class ActiveTransitionWindow(
    val fromClip: MainClip,
    val fromClipIndex: Int,
    val fromClipStartMs: Long,
    val fromClipDurationMs: Long,
    val toClip: MainClip,
    val toClipStartMs: Long,
    val toClipDurationMs: Long,
    val transition: ClipTransition,
    val progress: Float
)

enum class OverlayInOutAnimType(
    val label: String,
    val textOnly: Boolean = false
) {
    NONE("Nenhuma"),
    FADE("Fade"),
    POP_BOUNCE("Pop / Quicar"),
    ZOOM_IN("Zoom In"),
    ZOOM_OUT("Zoom Out"),
    SLIDE_LEFT("Deslizar ←"),
    SLIDE_RIGHT("Deslizar →"),
    SLIDE_UP("Deslizar ↑"),
    SLIDE_DOWN("Deslizar ↓"),
    SPIN("Girar"),
    ELASTIC("Elástico"),
    TYPEWRITER("Máq. Escrever", textOnly = true),
    BLUR("Desfoque"),
    WIPE_REVEAL("Revelar →"),
    DROP_BOUNCE("Cair & Quicar"),
    FLIP_3D("Virar 3D"),
    STRETCH("Esticar"),
    RISE_FADE("Subir Suave"),
    LETTER_POP("Letra a Letra", textOnly = true)
}

enum class OverlayLoopAnimType(val label: String) {
    NONE("Nenhum"),
    PULSE("Pulsar"),
    FLOAT("Flutuar"),
    SWING("Balançar"),
    SHAKE("Tremor"),
    SPIN_LOOP("Giro Contínuo"),
    BLINK("Piscar"),
    HEARTBEAT("Batimento"),
    WIGGLE("Sacudir"),
    BREATHE("Respirar"),
    HARD_SHAKE("Tremor Forte"),
    GLITCH("Glitch"),
    RAINBOW("Arco-íris")
}

data class OverlayAnimationConfig(
    val inType: OverlayInOutAnimType = OverlayInOutAnimType.NONE,
    val inDurationMs: Long = 500L,
    val outType: OverlayInOutAnimType = OverlayInOutAnimType.NONE,
    val outDurationMs: Long = 500L,
    val loopType: OverlayLoopAnimType = OverlayLoopAnimType.NONE,
    val loopSpeed: Float = 1.0f
) {
    fun isActive(): Boolean =
        inType != OverlayInOutAnimType.NONE ||
            outType != OverlayInOutAnimType.NONE ||
            loopType != OverlayLoopAnimType.NONE

    fun summaryBadge(): String = when {
        inType != OverlayInOutAnimType.NONE && outType != OverlayInOutAnimType.NONE -> "In/Out"
        loopType != OverlayLoopAnimType.NONE &&
            inType == OverlayInOutAnimType.NONE &&
            outType == OverlayInOutAnimType.NONE -> "Loop"
        else -> "Anim"
    }
}

data class EvaluatedOverlayAnim(
    val offsetXDelta: Float = 0f,
    val offsetYDelta: Float = 0f,
    val scaleMul: Float = 1f,
    val rotationDeltaDeg: Float = 0f,
    val alphaMul: Float = 1f,
    val textVisibleRatio: Float = 1f,
    /** Extra per-axis scale on top of [scaleMul] (3D flip, stretch, glitch squash). */
    val scaleXMul: Float = 1f,
    val scaleYMul: Float = 1f,
    /** 0 = sharp .. 1 = strongest blur; renderers map it to a radius relative to the content size. */
    val blurAmount: Float = 0f,
    /** Visible fraction of the content measured from its left edge (wipe reveal). */
    val revealFraction: Float = 1f,
    /** Text only: 0 = no letter shown .. 1 = every letter popped in and settled. */
    val letterPopRatio: Float = 1f,
    /** Chromatic RGB split strength 0..1. */
    val rgbSplit: Float = 0f,
    /** Hue rotation in degrees for the rainbow cycle. */
    val hueShiftDeg: Float = 0f
)

/**
 * Pure Kotlin Multiplatform math for overlay entrance/exit/loop animations and easing curves.
 */
object MotionMath {

    fun easeOutCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val inv = 1f - x
        return 1f - inv * inv * inv
    }

    fun easeInOutCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) {
            4f * x * x * x
        } else {
            val inv = -2f * x + 2f
            1f - (inv * inv * inv) / 2f
        }
    }

    fun easeOutBack(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val u = x - 1f
        return 1f + c3 * u * u * u + c1 * u * u
    }

    fun easeOutElastic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x == 0f || x == 1f) return x
        val c4 = (2.0 * PI / 3.0).toFloat()
        return (2.0.pow((-10f * x).toDouble()).toFloat() * sin((x * 10f - 0.75f) * c4)) + 1f
    }

    fun evaluateOverlayAnimation(
        config: OverlayAnimationConfig,
        localMs: Long,
        totalDurationMs: Long
    ): EvaluatedOverlayAnim {
        if (!config.isActive()) return EvaluatedOverlayAnim()

        val safeTotal = totalDurationMs.coerceAtLeast(40L)
        val safeLocal = localMs.coerceIn(0L, safeTotal)

        val rawIn = if (config.inType != OverlayInOutAnimType.NONE) config.inDurationMs.coerceAtLeast(100L) else 0L
        val rawOut = if (config.outType != OverlayInOutAnimType.NONE) config.outDurationMs.coerceAtLeast(100L) else 0L
        val sum = rawIn + rawOut
        val effInDur: Long
        val effOutDur: Long
        if (sum > safeTotal && sum > 0L) {
            val factor = safeTotal.toDouble() / sum.toDouble()
            effInDur = if (rawIn > 0L) (rawIn * factor).roundToInt().toLong().coerceAtLeast(20L) else 0L
            effOutDur = if (rawOut > 0L) (safeTotal - effInDur).coerceAtLeast(20L) else 0L
        } else {
            effInDur = rawIn
            effOutDur = rawOut
        }

        var offX = 0f
        var offY = 0f
        var scaleMul = 1f
        var rotDeg = 0f
        var alphaMul = 1f
        var visibleRatio = 1f
        var scaleXMul = 1f
        var scaleYMul = 1f
        var blur = 0f
        var reveal = 1f
        var letterPop = 1f
        var rgbSplit = 0f
        var hueDeg = 0f

        // 1. Entrance phase
        if (effInDur > 0L && safeLocal < effInDur) {
            val p = (safeLocal.toFloat() / effInDur.toFloat()).coerceIn(0f, 1f)
            val ev = evaluateInOutPhase(config.inType, p, isOut = false)
            offX += ev.offsetXDelta
            offY += ev.offsetYDelta
            scaleMul *= ev.scaleMul
            rotDeg += ev.rotationDeltaDeg
            alphaMul *= ev.alphaMul
            visibleRatio = minOf(visibleRatio, ev.textVisibleRatio)
            scaleXMul *= ev.scaleXMul
            scaleYMul *= ev.scaleYMul
            blur = maxOf(blur, ev.blurAmount)
            reveal = minOf(reveal, ev.revealFraction)
            letterPop = minOf(letterPop, ev.letterPopRatio)
        }

        // 2. Exit phase
        if (effOutDur > 0L && safeLocal > safeTotal - effOutDur) {
            val remaining = (safeTotal - safeLocal).coerceAtLeast(0L)
            val p = (1f - (remaining.toFloat() / effOutDur.toFloat())).coerceIn(0f, 1f)
            val ev = evaluateInOutPhase(config.outType, p, isOut = true)
            offX += ev.offsetXDelta
            offY += ev.offsetYDelta
            scaleMul *= ev.scaleMul
            rotDeg += ev.rotationDeltaDeg
            alphaMul *= ev.alphaMul
            visibleRatio = minOf(visibleRatio, ev.textVisibleRatio)
            scaleXMul *= ev.scaleXMul
            scaleYMul *= ev.scaleYMul
            blur = maxOf(blur, ev.blurAmount)
            reveal = minOf(reveal, ev.revealFraction)
            letterPop = minOf(letterPop, ev.letterPopRatio)
        }

        // 3. Continuous Loop phase
        if (config.loopType != OverlayLoopAnimType.NONE) {
            val spd = config.loopSpeed.coerceIn(0.25f, 3.0f)
            val phase = (safeLocal / 1000f) * spd * 2f * PI.toFloat()
            when (config.loopType) {
                OverlayLoopAnimType.NONE -> Unit
                OverlayLoopAnimType.PULSE -> {
                    scaleMul *= (1f + 0.08f * sin(phase))
                }
                OverlayLoopAnimType.FLOAT -> {
                    offY += 0.035f * sin(phase)
                }
                OverlayLoopAnimType.SWING -> {
                    rotDeg += 6.5f * sin(phase)
                }
                OverlayLoopAnimType.SHAKE -> {
                    offX += 0.018f * sin(phase * 3.1f)
                    offY += 0.012f * sin(phase * 4.3f + 0.7f)
                    rotDeg += 2.2f * sin(phase * 2.7f)
                }
                OverlayLoopAnimType.SPIN_LOOP -> {
                    rotDeg += ((safeLocal / 1000f) * spd * 360f) % 360f
                }
                OverlayLoopAnimType.BLINK -> {
                    alphaMul *= (0.6f + 0.4f * sin(phase)).coerceIn(0.15f, 1f)
                }
                OverlayLoopAnimType.HEARTBEAT -> {
                    scaleMul *= 1f + 0.15f * OverlayAnimFxMath.heartbeat(OverlayAnimFxMath.cycle(safeLocal, spd * 1.1f))
                }
                OverlayLoopAnimType.WIGGLE -> {
                    val w = OverlayAnimFxMath.wiggle(OverlayAnimFxMath.cycle(safeLocal, spd * 0.75f))
                    rotDeg += 9f * w.first
                    scaleMul *= 1f + 0.05f * w.second
                }
                OverlayLoopAnimType.BREATHE -> {
                    val b = 0.5f + 0.5f * cos(phase * 0.5f)
                    scaleMul *= 1f + 0.055f * b
                    alphaMul *= 0.78f + 0.22f * b
                }
                OverlayLoopAnimType.HARD_SHAKE -> {
                    val n = OverlayAnimFxMath.step(safeLocal, 24f * spd)
                    offX += 0.03f * OverlayAnimFxMath.signedNoise(n)
                    offY += 0.025f * OverlayAnimFxMath.signedNoise(n + 7919)
                    rotDeg += 3.5f * OverlayAnimFxMath.signedNoise(n + 104729)
                }
                OverlayLoopAnimType.GLITCH -> {
                    val n = OverlayAnimFxMath.step(safeLocal, 12f * spd)
                    val h = OverlayAnimFxMath.hash01(n)
                    if (h > 0.55f) {
                        val k = (h - 0.55f) / 0.45f
                        offX += 0.05f * OverlayAnimFxMath.signedNoise(n + 31) * (0.4f + 0.6f * k)
                        rgbSplit = maxOf(rgbSplit, 0.45f + 0.55f * OverlayAnimFxMath.hash01(n + 57))
                        scaleXMul *= 1f + 0.22f * (OverlayAnimFxMath.hash01(n + 83) - 0.5f)
                        if (OverlayAnimFxMath.hash01(n + 101) > 0.8f) alphaMul *= 0.55f
                    } else {
                        rgbSplit = maxOf(rgbSplit, 0.12f)
                    }
                }
                OverlayLoopAnimType.RAINBOW -> {
                    hueDeg += ((safeLocal / 1000f) * spd * 120f) % 360f
                }
            }
        }

        return EvaluatedOverlayAnim(
            offsetXDelta = offX,
            offsetYDelta = offY,
            scaleMul = scaleMul.coerceIn(0.001f, 6f),
            rotationDeltaDeg = rotDeg,
            alphaMul = alphaMul.coerceIn(0f, 1f),
            textVisibleRatio = visibleRatio.coerceIn(0f, 1f),
            scaleXMul = scaleXMul.coerceIn(0.001f, 6f),
            scaleYMul = scaleYMul.coerceIn(0.001f, 6f),
            blurAmount = blur.coerceIn(0f, 1f),
            revealFraction = reveal.coerceIn(0f, 1f),
            letterPopRatio = letterPop.coerceIn(0f, 1f),
            rgbSplit = rgbSplit.coerceIn(0f, 1f),
            hueShiftDeg = hueDeg % 360f
        )
    }

    private fun evaluateInOutPhase(
        type: OverlayInOutAnimType,
        p: Float,
        isOut: Boolean
    ): EvaluatedOverlayAnim {
        // For exit animations, run the curve backwards (1 -> 0) and mirror slide direction nicely
        val t = if (isOut) (1f - p).coerceIn(0f, 1f) else p.coerceIn(0f, 1f)
        val ec = easeOutCubic(t)
        return when (type) {
            OverlayInOutAnimType.NONE -> EvaluatedOverlayAnim()
            OverlayInOutAnimType.FADE -> EvaluatedOverlayAnim(alphaMul = ec)
            OverlayInOutAnimType.POP_BOUNCE -> EvaluatedOverlayAnim(
                scaleMul = easeOutBack(t).coerceAtLeast(0.01f),
                alphaMul = (t * 2.5f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.ZOOM_IN -> EvaluatedOverlayAnim(
                scaleMul = (0.15f + 0.85f * ec).coerceAtLeast(0.01f),
                alphaMul = ec
            )
            OverlayInOutAnimType.ZOOM_OUT -> EvaluatedOverlayAnim(
                scaleMul = (2.1f - 1.1f * ec).coerceAtLeast(0.01f),
                alphaMul = ec
            )
            OverlayInOutAnimType.SLIDE_LEFT -> EvaluatedOverlayAnim(
                offsetXDelta = (1f - ec) * (if (isOut) -0.95f else 0.95f),
                alphaMul = (t * 3f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.SLIDE_RIGHT -> EvaluatedOverlayAnim(
                offsetXDelta = (1f - ec) * (if (isOut) 0.95f else -0.95f),
                alphaMul = (t * 3f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.SLIDE_UP -> EvaluatedOverlayAnim(
                offsetYDelta = (1f - ec) * (if (isOut) -0.85f else 0.85f),
                alphaMul = (t * 3f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.SLIDE_DOWN -> EvaluatedOverlayAnim(
                offsetYDelta = (1f - ec) * (if (isOut) 0.85f else -0.85f),
                alphaMul = (t * 3f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.SPIN -> EvaluatedOverlayAnim(
                scaleMul = (0.2f + 0.8f * ec).coerceAtLeast(0.01f),
                rotationDeltaDeg = (1f - ec) * (if (isOut) 360f else -360f),
                alphaMul = ec
            )
            OverlayInOutAnimType.ELASTIC -> EvaluatedOverlayAnim(
                scaleMul = easeOutElastic(t).coerceAtLeast(0.01f),
                alphaMul = (t * 3f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.TYPEWRITER -> EvaluatedOverlayAnim(
                textVisibleRatio = t.coerceIn(0f, 1f),
                alphaMul = if (t <= 0.01f) 0f else 1f
            )
            OverlayInOutAnimType.BLUR -> EvaluatedOverlayAnim(
                blurAmount = 1f - ec,
                scaleMul = 1.06f - 0.06f * ec,
                alphaMul = (t * 2f).coerceIn(0f, 1f)
            )
            // The quick fade keeps the entrance visible on renderers that cannot clip (Android preview).
            OverlayInOutAnimType.WIPE_REVEAL -> EvaluatedOverlayAnim(
                revealFraction = easeInOutCubic(t),
                alphaMul = (t * 4f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.DROP_BOUNCE -> if (isOut) {
                val fall = 1f - t
                EvaluatedOverlayAnim(
                    offsetYDelta = 0.9f * fall * fall,
                    rotationDeltaDeg = 10f * fall * fall,
                    alphaMul = (t * 3f).coerceIn(0f, 1f)
                )
            } else {
                EvaluatedOverlayAnim(
                    offsetYDelta = -0.6f * (1f - OverlayAnimFxMath.easeOutBounce(t)),
                    alphaMul = (t * 5f).coerceIn(0f, 1f)
                )
            }
            OverlayInOutAnimType.FLIP_3D -> EvaluatedOverlayAnim(
                scaleXMul = abs(cos((1f - easeOutBack(t)) * (PI.toFloat() / 2f))).coerceAtLeast(0.001f),
                alphaMul = (t * 3f).coerceIn(0f, 1f)
            )
            OverlayInOutAnimType.STRETCH -> {
                val e = easeOutBack(t)
                EvaluatedOverlayAnim(
                    scaleXMul = (1f + 1.4f * (1f - e)).coerceAtLeast(0.05f),
                    scaleYMul = (1f - 0.75f * (1f - e)).coerceAtLeast(0.05f),
                    alphaMul = (t * 3f).coerceIn(0f, 1f)
                )
            }
            OverlayInOutAnimType.RISE_FADE -> EvaluatedOverlayAnim(
                offsetYDelta = (1f - ec) * (if (isOut) -0.14f else 0.14f),
                blurAmount = 0.3f * (1f - ec),
                alphaMul = ec
            )
            OverlayInOutAnimType.LETTER_POP -> EvaluatedOverlayAnim(
                letterPopRatio = t.coerceIn(0f, 1f),
                alphaMul = if (t <= 0.001f) 0f else 1f
            )
        }
    }

    fun applyTypewriterText(text: String, visibleRatio: Float): String {
        if (visibleRatio >= 0.999f) return text
        if (visibleRatio <= 0.001f || text.isEmpty()) return " "
        val count = (text.length * visibleRatio).roundToInt().coerceIn(1, text.length)
        return text.take(count)
    }
}
