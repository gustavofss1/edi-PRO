package com.edipro.videoeditor.export

import android.content.Context
import android.opengl.GLES20
import android.util.Log
import androidx.annotation.OptIn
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

/**
 * A full-frame overlay whose pixels can be handed out either in straight alpha (for Media3's own overlay mix)
 * or premultiplied, with colour above alpha where particles add light (for [PremultipliedOverlayEffect]).
 */
internal interface PremultipliedOverlaySource {
    /** Set by [PremultipliedOverlayEffect] before the first frame: true = premultiplied output. */
    var premultipliedOutput: Boolean
}

/**
 * Mixes a full-frame premultiplied overlay over the video as `overlay.rgb + video.rgb * (1 - overlay.a)`.
 *
 * For ordinary layers this is exactly what Media3's OverlayEffect does with a straight-alpha bitmap (same SDR
 * working colours, no colour conversion), but premultiplied pixels can also carry light above their alpha: a
 * particle glow over the transparent canvas then adds to the video like on the desktop, instead of covering it
 * (which gives fire a dark rim and its light a grey haze over bright footage).
 *
 * The overlay bitmap must have the frame's size (the effect runs after Presentation). HDR input, or a device
 * that cannot build the program, falls back to Media3's OverlayEffect with a straight-alpha overlay.
 */
@OptIn(UnstableApi::class)
internal class PremultipliedOverlayEffect<T>(private val overlay: T) : GlEffect
    where T : BitmapOverlay, T : PremultipliedOverlaySource {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        if (!useHdr) {
            try {
                val program = PremultipliedOverlayShaderProgram(overlay)
                overlay.premultipliedOutput = true
                return program
            } catch (e: Exception) {
                // A driver that rejects the program: export with Media3's own mix rather than fail.
                Log.w(TAG, "Premultiplied overlay mix unavailable; using Media3's overlay mix", e)
            }
        }
        overlay.premultipliedOutput = false
        return OverlayEffect(listOf<TextureOverlay>(overlay)).toGlShaderProgram(context, useHdr)
    }

    private companion object {
        const val TAG = "PremultipliedOverlay"
    }
}

/** The GL side of [PremultipliedOverlayEffect]; mirrors Media3's OverlayShaderProgram for one SDR overlay. */
@OptIn(UnstableApi::class)
private class PremultipliedOverlayShaderProgram(private val overlay: TextureOverlay) :
    BaseGlShaderProgram(/* useHighPrecisionColorComponents = */ false, /* texturePoolCapacity = */ 1) {

    private val glProgram: GlProgram = try {
        GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).also {
            it.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val size = Size(inputWidth, inputHeight)
        overlay.configure(size)
        return size
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            val overlayTexId = overlay.getTextureId(presentationTimeUs)
            glProgram.setSamplerTexIdUniform("uVideoTexSampler", inputTexId, /* texUnitIndex = */ 0)
            glProgram.setSamplerTexIdUniform("uOverlayTexSampler", overlayTexId, /* texUnitIndex = */ 1)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, /* first = */ 0, /* count = */ 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        overlay.release()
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
