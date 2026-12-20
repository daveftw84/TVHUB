package com.example.tvhub

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.Effect
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.exoplayer.ExoPlayer

/**
 * AMD FidelityFX Super Resolution 1 (FSR 1, MIT licence) for video: EASU (edge-adaptive upscale to the screen's
 * resolution) then RCAS (sharpening), as GPU shaders in the player. Works on any GPU (Shield, Fire TV, phones).
 * DLSS and FSR 4 need NVIDIA RTX / AMD RDNA 4 PC graphics and game-engine integration, so they can't run here.
 * Settings > Media Player > Video upscaling. Turns itself off for the session if the device can't run it.
 */
object Upscale {
    const val KEY = "video_upscale"     // off, fsr
    const val SHARP = "video_upscale_sharpness"   // 0 (sharpest) .. 2 stops
    val on: Boolean get() = Opt.str(KEY, "off") == "fsr" && !failed
    @Volatile private var failed = false

    private const val VERTEX = """#version 100
attribute vec4 aFramePosition;
varying vec2 vTex;
void main() { gl_Position = aFramePosition; vTex = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5); }"""

    private const val EASU = """#version 100
precision highp float;
uniform sampler2D uTexSampler;
uniform vec2 uIn;   // input size in pixels
uniform vec2 uOut;  // output size in pixels
varying vec2 vTex;
vec3 T(vec2 fp, float x, float y) { return texture2D(uTexSampler, (fp + vec2(x, y) + 0.5) / uIn).rgb; }
float L(vec3 c) { return c.b * 0.5 + (c.r * 0.5 + c.g); }
void setF(inout vec2 dir, inout float len, vec2 pp, float w, float lA, float lB, float lC, float lD, float lE) {
    float dc = lD - lC; float cb = lC - lB;
    float lenX = max(abs(dc), abs(cb)); lenX = 1.0 / max(lenX, 1e-5);
    float dirX = lD - lB; dir.x += dirX * w;
    lenX = clamp(abs(dirX) * lenX, 0.0, 1.0); lenX *= lenX; len += lenX * w;
    float ec = lE - lC; float ca = lC - lA;
    float lenY = max(abs(ec), abs(ca)); lenY = 1.0 / max(lenY, 1e-5);
    float dirY = lE - lA; dir.y += dirY * w;
    lenY = clamp(abs(dirY) * lenY, 0.0, 1.0); lenY *= lenY; len += lenY * w;
}
void tap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len, float lob, float clp, vec3 c) {
    vec2 v = vec2(off.x * dir.x + off.y * dir.y, off.x * (-dir.y) + off.y * dir.x) * len;
    float d2 = min(v.x * v.x + v.y * v.y, clp);
    float wB = 0.4 * d2 - 1.0; float wA = lob * d2 - 1.0;
    wB *= wB; wA *= wA;
    wB = 1.5625 * wB - 0.5625;
    float w = wB * wA; aC += c * w; aW += w;
}
void main() {
    vec2 pp = vTex * uOut * (uIn / uOut) - 0.5;
    vec2 fp = floor(pp); pp -= fp;
    vec3 b = T(fp, 0.0, -1.0), c = T(fp, 1.0, -1.0);
    vec3 e = T(fp, -1.0, 0.0), f = T(fp, 0.0, 0.0), g = T(fp, 1.0, 0.0), h = T(fp, 2.0, 0.0);
    vec3 i = T(fp, -1.0, 1.0), j = T(fp, 0.0, 1.0), k = T(fp, 1.0, 1.0), l = T(fp, 2.0, 1.0);
    vec3 n = T(fp, 0.0, 2.0), o = T(fp, 1.0, 2.0);
    float bL = L(b), cL = L(c), eL = L(e), fL = L(f), gL = L(g), hL = L(h), iL = L(i), jL = L(j), kL = L(k), lL = L(l), nL = L(n), oL = L(o);
    vec2 dir = vec2(0.0); float len = 0.0;
    setF(dir, len, pp, (1.0 - pp.x) * (1.0 - pp.y), bL, eL, fL, gL, jL);
    setF(dir, len, pp, pp.x * (1.0 - pp.y), cL, fL, gL, hL, kL);
    setF(dir, len, pp, (1.0 - pp.x) * pp.y, fL, iL, jL, kL, nL);
    setF(dir, len, pp, pp.x * pp.y, gL, jL, kL, lL, oL);
    float dirR = dir.x * dir.x + dir.y * dir.y;
    bool zro = dirR < (1.0 / 32768.0);
    dirR = zro ? 1.0 : inversesqrt(dirR);
    dir.x = zro ? 1.0 : dir.x;
    dir *= dirR;
    len = len * 0.5; len *= len;
    float stretch = (dir.x * dir.x + dir.y * dir.y) / max(abs(dir.x), abs(dir.y));
    vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
    float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;
    float clp = 1.0 / lob;
    vec3 mn = min(min(f, g), min(j, k));
    vec3 mx = max(max(f, g), max(j, k));
    vec3 aC = vec3(0.0); float aW = 0.0;
    tap(aC, aW, vec2(0.0, -1.0) - pp, dir, len2, lob, clp, b);
    tap(aC, aW, vec2(1.0, -1.0) - pp, dir, len2, lob, clp, c);
    tap(aC, aW, vec2(-1.0, 1.0) - pp, dir, len2, lob, clp, i);
    tap(aC, aW, vec2(0.0, 1.0) - pp, dir, len2, lob, clp, j);
    tap(aC, aW, vec2(0.0, 0.0) - pp, dir, len2, lob, clp, f);
    tap(aC, aW, vec2(-1.0, 0.0) - pp, dir, len2, lob, clp, e);
    tap(aC, aW, vec2(1.0, 1.0) - pp, dir, len2, lob, clp, k);
    tap(aC, aW, vec2(2.0, 1.0) - pp, dir, len2, lob, clp, l);
    tap(aC, aW, vec2(2.0, 0.0) - pp, dir, len2, lob, clp, h);
    tap(aC, aW, vec2(1.0, 0.0) - pp, dir, len2, lob, clp, g);
    tap(aC, aW, vec2(1.0, 2.0) - pp, dir, len2, lob, clp, o);
    tap(aC, aW, vec2(0.0, 2.0) - pp, dir, len2, lob, clp, n);
    gl_FragColor = vec4(min(mx, max(mn, aC / max(aW, 1e-5))), 1.0);
}"""

    private const val RCAS = """#version 100
precision highp float;
uniform sampler2D uTexSampler;
uniform vec2 uIn;
uniform float uSharp;   // exp2(-stops)
varying vec2 vTex;
vec3 T(vec2 o) { return texture2D(uTexSampler, vTex + o / uIn).rgb; }
void main() {
    vec3 b = T(vec2(0.0, -1.0)), d = T(vec2(-1.0, 0.0)), e = T(vec2(0.0)), f = T(vec2(1.0, 0.0)), h = T(vec2(0.0, 1.0));
    vec3 mn4 = min(min(b, d), min(f, h));
    vec3 mx4 = max(max(b, d), max(f, h));
    vec3 hitMin = mn4 / max(4.0 * mx4, 1e-5);
    vec3 hitMax = (1.0 - mx4) / min(4.0 * mn4 - 4.0, -1e-5);
    vec3 lobeRGB = max(-hitMin, hitMax);
    float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * uSharp;
    gl_FragColor = vec4(clamp((lobe * (b + d + h + f) + e) / (4.0 * lobe + 1.0), 0.0, 1.0), 1.0);
}"""

    private class Pass(private val fragment: String, private val target: Size?, private val sharp: Float) : BaseGlShaderProgram(false, 1) {
        private val program: GlProgram = try { GlProgram(VERTEX, fragment) } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
        private var inSize = Size(1, 1); private var outSize = Size(1, 1)
        init { program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            inSize = Size(inputWidth, inputHeight)
            outSize = target?.let { t ->
                // Fit the screen keeping the shape; never shrink.
                val s = minOf(t.width.toFloat() / inputWidth, t.height.toFloat() / inputHeight).coerceAtLeast(1f)
                Size((inputWidth * s).toInt(), (inputHeight * s).toInt())
            } ?: inSize
            return outSize
        }
        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                program.use()
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                program.setFloatsUniform("uIn", floatArrayOf(inSize.width.toFloat(), inSize.height.toFloat()))
                if (target != null) program.setFloatsUniform("uOut", floatArrayOf(outSize.width.toFloat(), outSize.height.toFloat()))
                else program.setFloatUniform("uSharp", sharp)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e, presentationTimeUs) }
        }
        override fun release() { super.release(); try { program.delete() } catch (_: Exception) {} }
    }

    private class PassEffect(private val fragment: String, private val target: Size?, private val sharp: Float) : GlEffect {
        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Pass(fragment, target, sharp)
    }

    /** The screen's resolution (4K on a 4K TV), the EASU target. */
    private fun screen(ctx: Context): Size {
        val dm = (ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val mode = dm?.mode
        val w = maxOf(mode?.physicalWidth ?: 1920, mode?.physicalHeight ?: 1080); val h = minOf(mode?.physicalWidth ?: 1920, mode?.physicalHeight ?: 1080)
        return Size(w, h)
    }

    fun effects(ctx: Context): List<Effect> {
        val stops = Opt.str(SHARP, "0.2").toFloatOrNull() ?: 0.2f
        return listOf(PassEffect(EASU, screen(ctx), 1f), PassEffect(RCAS, null, Math.pow(2.0, -stops.toDouble()).toFloat()))
    }

    /** Adds FSR to [p] when it's on; switches it off for this session if the device can't run it. */
    fun attach(ctx: Context, p: ExoPlayer) {
        if (!on) return
        runCatching { p.setVideoEffects(effects(ctx)) }.onFailure { failed = true; return }
        p.addListener(object : Player.Listener {
            var handled = false
            override fun onPlayerError(error: PlaybackException) {
                if (handled) return   // turned off once already: later errors are the player's own to handle
                var c: Throwable? = error
                while (c != null) {
                    if (c is VideoFrameProcessingException || c.javaClass.name.contains("VideoFrameProcessor") || c.javaClass.name.contains("VideoSink")) {
                        failed = true; handled = true
                        p.setVideoEffects(emptyList()); p.prepare(); p.play()
                        android.widget.Toast.makeText(ctx, Ui.tr("Video upscaling isn't supported on this device; turned off."), android.widget.Toast.LENGTH_LONG).show()
                        return
                    }
                    c = c.cause
                }
            }
        })
    }
}
