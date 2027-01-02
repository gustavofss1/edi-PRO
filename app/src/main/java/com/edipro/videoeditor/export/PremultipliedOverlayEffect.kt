package com.edipro.videoeditor.export

import android.content.Context
import android.opengl.GLES20
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import kotlin.coroutines.cancellation.CancellationException

/**
 * A full-frame overlay whose pixels can be handed out either in straight alpha (for Media3's own overlay mix)
 * or premultiplied, with colour above alpha where particles add light (for [PremultipliedOverlayEffect]).
 */
internal interface PremultipliedOverlaySource {
    /** Set by [PremultipliedOverlayEffect] when it builds a program: true = premultiplied output. */
    var premultipliedOutput: Boolean

    /**
     * Set when the premultiplied mix failed on this device (program build, configure, draw or release). Later
     * clips then use Media3's own mix, and a failed export is redone with it (see [PremultipliedMixFallback]).
     */
    var premultipliedMixFailed: Boolean
}

/**
 * The fallback rules of [PremultipliedOverlayEffect]: Media3's own overlay mix takes over whenever the
 * premultiplied mix fails. Pure Kotlin so the rules run in JVM tests.
 */
internal object PremultipliedMixFallback {

    /**
     * The premultiplied program when the frame is SDR and the mix has not failed yet in this export, built by
     * [premultiplied]; otherwise, or when building it throws (shader compile or link error, missing attribute),
     * Media3's program built by [stock]. Sets [PremultipliedOverlaySource.premultipliedOutput] to match.
     */
    fun <P> pickProgram(
        source: PremultipliedOverlaySource,
        useHdr: Boolean,
        premultiplied: () -> P,
        stock: () -> P,
        onPremultipliedFailure: (Exception) -> Unit
    ): P {
        if (!useHdr && !source.premultipliedMixFailed) {
            try {
                val program = premultiplied()
                source.premultipliedOutput = true
                return program
            } catch (e: Exception) {
                source.premultipliedMixFailed = true
                onPremultipliedFailure(e)
            }
        }
        source.premultipliedOutput = false
        return stock()
    }

    /**
     * Whether an export that failed with [error] should be redone with Media3's own mix: the clip being mixed
     * used the premultiplied mix, and either that mix failed or the frame chain it runs in did (the GPU side
     * of an export, where a device-specific problem of the mix would surface). Never after cancellation.
     */
    fun shouldRetryWithStockMix(
        source: PremultipliedOverlaySource,
        error: Throwable,
        isFrameProcessingError: (Throwable) -> Boolean
    ): Boolean {
        if (error is CancellationException) return false
        if (!source.premultipliedOutput) return false
        return source.premultipliedMixFailed || isFrameProcessingError(error)
    }

    /**
     * Runs [attempt] with the premultiplied mix when [premultipliedFirst], then once more with Media3's own mix
     * if that attempt fails and [shouldRetry] says so; [beforeRetry] runs in between (clean-up, status). A
     * failed retry throws its own error, with the first one attached as suppressed.
     */
    suspend fun <R> runWithStockMixRetry(
        premultipliedFirst: Boolean,
        attempt: suspend (premultipliedMix: Boolean) -> R,
        shouldRetry: (Throwable) -> Boolean,
        beforeRetry: suspend (Throwable) -> Unit
    ): R {
        if (!premultipliedFirst) return attempt(false)
        val firstError = try {
            return attempt(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!shouldRetry(e)) throw e
            e
        }
        beforeRetry(firstError)
        try {
            return attempt(false)
        } catch (e: Exception) {
            if (e !is CancellationException && e !== firstError) e.addSuppressed(firstError)
            throw e
        }
    }
}

/**
 * Mixes a full-frame premultiplied overlay over the video as `overlay.rgb + video.rgb * (1 - overlay.a)`.
 *
 * For ordinary layers this is exactly what Media3's OverlayEffect does with a straight-alpha bitmap (same SDR
 * working colours, no colour conversion), but premultiplied pixels can also carry light above their alpha: a
 * particle glow over the transparent canvas then adds to the video like on the desktop, instead of covering it
 * (which gives fire a dark rim and its light a grey haze over bright footage).
 *
 * The overlay bitmap must have the frame's size (the effect runs after Presentation). HDR input, a device that
 * cannot build the program, or an earlier failure of the mix in the same export falls back to Media3's
 * OverlayEffect with a straight-alpha overlay; a failure while frames are being drawn fails that export, which
 * the export engine then redoes once with Media3's mix ([PremultipliedMixFallback.runWithStockMixRetry]).
 */
@OptIn(UnstableApi::class)
internal class PremultipliedOverlayEffect<T>(private val overlay: T) : GlEffect
    where T : BitmapOverlay, T : PremultipliedOverlaySource {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        PremultipliedMixFallback.pickProgram(
            source = overlay,
            useHdr = useHdr,
            premultiplied = { PremultipliedOverlayShaderProgram(overlay, overlay) },
            stock = { OverlayEffect(listOf<TextureOverlay>(overlay)).toGlShaderProgram(context, useHdr) },
            onPremultipliedFailure = { e ->
                Log.w(TAG, "Premultiplied overlay mix unavailable; using Media3's overlay mix", e)
            }
        )

    private companion object {
        const val TAG = "PremultipliedOverlay"
    }
}

/**
 * The GL side of [PremultipliedOverlayEffect]; mirrors Media3's OverlayShaderProgram for one SDR overlay. Any
 * failure marks [source] as failed before it reaches Media3 (which then fails the export).
 */
@OptIn(UnstableApi::class)
private class PremultipliedOverlayShaderProgram(
    private val overlay: TextureOverlay,
    private val source: PremultipliedOverlaySource
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents = */ false, /* texturePoolCapacity = */ 1) {

    private val glProgram: GlProgram = buildProgram()

    override fun configure(inputWidth: Int, inputHeight: Int): Size = guarded(C.TIME_UNSET) {
        val size = Size(inputWidth, inputHeight)
        overlay.configure(size)
        size
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) = guarded(presentationTimeUs) {
        glProgram.use()
        // Draws this frame's layers (BitmapOverlay.getBitmap) and uploads them when they changed.
        val overlayTexId = overlay.getTextureId(presentationTimeUs)
        glProgram.setSamplerTexIdUniform("uVideoTexSampler", inputTexId, /* texUnitIndex = */ 0)
        glProgram.setSamplerTexIdUniform("uOverlayTexSampler", overlayTexId, /* texUnitIndex = */ 1)
        glProgram.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, /* first = */ 0, /* count = */ 4)
        GlUtil.checkGlError()
    }

    override fun release() = guarded(C.TIME_UNSET) {
        super.release()
        glProgram.delete()
        overlay.release()
    }

    private inline fun <R> guarded(presentationTimeUs: Long, block: () -> R): R = try {
        block()
    } catch (e: Exception) {
        source.premultipliedMixFailed = true
        throw e as? VideoFrameProcessingException ?: VideoFrameProcessingException(e, presentationTimeUs)
    }

    private fun buildProgram(): GlProgram {
        val program = try {
            GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        try {
            program.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        } catch (e: Exception) {
            runCatching { program.delete() }
            throw VideoFrameProcessingException(e)
        }
        return program
    }

    private companion object {
        // Bitmaps are stored top row first and GL textures bottom row first: the overlay is sampled flipped,
        // as Media3's BitmapOverlay does.
        const val VERTEX_SHADER = """#version 100
attribute vec4 aFramePosition;
varying vec2 vVideoTexSamplingCoord;
varying vec2 vOverlayTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vVideoTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
  vOverlayTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, 0.5 - aFramePosition.y * 0.5);
}
"""

        // Premultiplied "over" that lets colour exceed alpha (light), clamped like an 8-bit target.
        const val FRAGMENT_SHADER = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uVideoTexSampler;
uniform sampler2D uOverlayTexSampler;
varying vec2 vVideoTexSamplingCoord;
varying vec2 vOverlayTexSamplingCoord;
void main() {
  vec4 videoColor = texture2D(uVideoTexSampler, vVideoTexSamplingCoord);
  vec4 overlayColor = texture2D(uOverlayTexSampler, vOverlayTexSamplingCoord);
  gl_FragColor = vec4(
      min(overlayColor.rgb + videoColor.rgb * (1.0 - overlayColor.a), vec3(1.0)),
      overlayColor.a + videoColor.a * (1.0 - overlayColor.a));
}
"""
    }
}
