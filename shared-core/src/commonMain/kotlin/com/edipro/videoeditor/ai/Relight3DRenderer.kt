package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightTargetZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
object Relight3DRenderer {

    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * Computes aspect-preserving dimensions aligned to multiples of 14 (required by Depth Anything V2 ViT patch=14).
     */
    fun computeDepthInferenceSize(srcWidth: Int, srcHeight: Int, maxDim: Int): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(14)
        val safeH = srcHeight.coerceAtLeast(14)
        val scale = maxDim.toFloat() / max(safeW, safeH).toFloat()
        val rawW = (safeW * scale).roundToInt().coerceAtLeast(14)
        val rawH = (safeH * scale).roundToInt().coerceAtLeast(14)
        val alignedW = max(14, ((rawW + 7) / 14) * 14)
        val alignedH = max(14, ((rawH + 7) / 14) * 14)
        return alignedW to alignedH
    }

    /**
     * Converts ARGB pixels into ImageNet-normalized float32 NCHW [1, 3, H, W] expected by Depth Anything V2.
     */
    fun preprocessRgbToImageNetNchw(pixels: IntArray, width: Int, height: Int): FloatArray {
        val plane = width * height
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        val mR = IMAGENET_MEAN[0]
        val mG = IMAGENET_MEAN[1]
        val mB = IMAGENET_MEAN[2]
        val sR = 1f / IMAGENET_STD[0]
        val sG = 1f / IMAGENET_STD[1]
        val sB = 1f / IMAGENET_STD[2]
        for (i in 0 until plane) {
            val c = pixels[i]
            out[i] = (((c ushr 16) and 0xFF) * inv255 - mR) * sR
            out[plane + i] = (((c ushr 8) and 0xFF) * inv255 - mG) * sG
            out[2 * plane + i] = ((c and 0xFF) * inv255 - mB) * sB
        }
        return out
    }

    /**
     * Robustly normalizes raw Depth Anything V2 output [0..N) to [0f..1f] using 2nd..98th percentile clamping
     * (prevents single outlier pixels from compressing dynamic range) and applies gentle smoothing so 3D
     * surface normals look silky smooth on human skin and faces.
     */
    fun normalizeAndSmoothDepth(rawDepth: FloatArray, width: Int, height: Int): FloatArray {
        val n = width * height
        if (n <= 0 || rawDepth.isEmpty()) return FloatArray(n)

        // Subsample up to ~4096 points to compute fast 2%..98% robust percentiles
        val step = max(1, n / 4096)
        val sampleCount = (n + step - 1) / step
        val samples = FloatArray(sampleCount)
        var si = 0
        var idx = 0
        while (idx < n && si < sampleCount) {
            val v = rawDepth[idx]
            samples[si++] = if (v.isFinite()) v else 0f
            idx += step
        }
        samples.sort(0, si)
        val lo = samples[(si * 0.02f).toInt().coerceIn(0, max(0, si - 1))]
        val hi = samples[(si * 0.98f).toInt().coerceIn(0, max(0, si - 1))]
        val span = (hi - lo).takeIf { it > 1e-5f } ?: 1f

        val norm = FloatArray(n)
        for (i in 0 until n) {
            val v = rawDepth[i]
            norm[i] = if (v.isFinite()) ((v - lo) / span).coerceIn(0f, 1f) else 0f
        }

        // Gentle separable 2-pass smoothing (radius 2) eliminates ViT patch seams on faces
        return smoothFloatGrid(norm, width, height, radius = 2)
    }

    /**
     * Fast separable box-blur smoothing for a 2D float grid.
     */
    fun smoothFloatGrid(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0 || w < 3 || h < 3) return src.copyOf()
        val temp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        val win = (2 * radius + 1).toFloat()

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (k in -radius..radius) {
                acc += src[row + k.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                temp[row + x] = acc / win
                val remX = (x - radius).coerceIn(0, w - 1)
                val addX = (x + radius + 1).coerceIn(0, w - 1)
                acc += src[row + addX] - src[row + remX]
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var acc = 0f
            for (k in -radius..radius) {
                acc += temp[k.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                dst[y * w + x] = acc / win
                val remY = (y - radius).coerceIn(0, h - 1)
                val addY = (y + radius + 1).coerceIn(0, h - 1)
                acc += temp[addY * w + x] - temp[remY * w + x]
            }
        }
        return dst
    }

    /**
     * Synthesizes a smooth pseudo-3D portrait depth proxy when the user adjusts lights BEFORE
     * running Depth Anything V2 ONNX, so lighting responds immediately in real time.
     */
    fun synthesizeFallbackDepth(pixels: IntArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val invW = 1f / max(1, w - 1).toFloat()
        val invH = 1f / max(1, h - 1).toFloat()
        for (y in 0 until h) {
            val ny = (y * invH - 0.52f) * 1.45f
            val row = y * w
            for (x in 0 until w) {
                val nx = (x * invW - 0.50f) * 1.75f
                val radial = (1f - sqrt(nx * nx + ny * ny)).coerceIn(0f, 1f)
                val c = pixels[row + x]
                val luma = (0.299f * ((c ushr 16) and 0xFF) +
                    0.587f * ((c ushr 8) and 0xFF) +
                    0.114f * (c and 0xFF)) / 255f
                out[row + x] = (radial * 0.65f + luma * 0.35f).coerceIn(0f, 1f)
            }
        }
        return smoothFloatGrid(out, w, h, radius = 2)
    }

    /**
     * Computes 3D surface normals (nx, ny, nz) per pixel from a depth map where higher z = closer to camera.
     * Returned as interleaved FloatArray of length 3 * w * h: [nx, ny, nz, ...].
     */
    fun computeSurfaceNormals(
        depth01: FloatArray,
        w: Int,
        h: Int,
        reliefStrength: Float
    ): FloatArray {
        val normals = FloatArray(w * h * 3)
        // True normalized spatial derivative: dz/du = (sobelX / 8) * w, scaled by physical depth aspect (~0.30)
        val depthScale = reliefStrength.coerceIn(0.15f, 3.0f) * 0.30f
        val kx = (w.toFloat() / 8f) * depthScale
        val ky = (h.toFloat() / 8f) * depthScale

        for (y in 0 until h) {
            val ym = max(0, y - 1)
            val yp = min(h - 1, y + 1)
            val rowM = ym * w
            val rowC = y * w
            val rowP = yp * w
            for (x in 0 until w) {
                val xm = max(0, x - 1)
                val xp = min(w - 1, x + 1)

                // 3x3 Sobel gradients
                val dzdx = (depth01[rowM + xp] + 2f * depth01[rowC + xp] + depth01[rowP + xp]) -
                    (depth01[rowM + xm] + 2f * depth01[rowC + xm] + depth01[rowP + xm])
                val dzdy = (depth01[rowP + xm] + 2f * depth01[rowP + x] + depth01[rowP + xp]) -
                    (depth01[rowM + xm] + 2f * depth01[rowM + x] + depth01[rowM + xp])

                // Higher z = closer to camera (+Z), so surface normal tilts opposite to positive gradient
                val nx = -dzdx * kx
                val ny = -dzdy * ky
                val nz = 1.0f
                val invLen = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                val base = (rowC + x) * 3
                normals[base] = nx * invLen
                normals[base + 1] = ny * invLen
                normals[base + 2] = nz * invLen
            }
        }
        return normals
    }

    /**
     * Renders physically-based 3D relighting (and optional 3D depth portrait blur) on ARGB pixel array.
     * Preserves original pixel alpha so transparent cutout layers stay cleanly masked!
     */
    fun relightPixels(
        srcPixels: IntArray,
        width: Int,
        height: Int,
        depth01: FloatArray,
        depthW: Int,
        depthH: Int,
        config: RelightData,
        localOutputTimeMs: Long
    ): IntArray {
        val n = width * height
        if (!config.enabled || n <= 0) return srcPixels.copyOf()

        // Optional 3D depth portrait blur on background pixels before applying lights
        val basePixels = if (config.portraitBlur > 0.02f && depth01.isNotEmpty()) {
            applyDepthPortraitBlur(
                srcPixels = srcPixels,
                w = width,
                h = height,
                depth01 = depth01,
                depthW = depthW,
                depthH = depthH,
                depthSplit = config.depthSplit,
                blurAmount = config.portraitBlur
            )
        } else {
            srcPixels
        }

        // Precompute 3D normals once on the compact depth grid
        val normals = computeSurfaceNormals(depth01, depthW, depthH, config.reliefStrength)

        // Pre-unpack enabled virtual lights into flat primitive arrays for zero allocations in pixel loop
        val activeLights = config.lights.filter { it.enabled && it.intensity > 0.005f }
        val lightCount = activeLights.size
        val lType = IntArray(lightCount)
        val lZone = IntArray(lightCount)
        val lX = FloatArray(lightCount)
        val lY = FloatArray(lightCount)
        val lZ = FloatArray(lightCount)
        val lInt = FloatArray(lightCount)
        val lRad = FloatArray(lightCount)
        val lSoft = FloatArray(lightCount)
        val lR = FloatArray(lightCount)
        val lG = FloatArray(lightCount)
        val lB = FloatArray(lightCount)

        for (i in 0 until lightCount) {
            val l = activeLights[i]
            val pose = l.evaluateAt(localOutputTimeMs)
            lType[i] = l.type.ordinal
            lZone[i] = l.targetZone.ordinal
            lX[i] = pose.x
            lY[i] = pose.y
            lZ[i] = pose.z
            lInt[i] = pose.intensity.coerceIn(0f, 2.5f)
            lRad[i] = pose.radius.coerceIn(0.12f, 1.8f)
            lSoft[i] = l.softness.coerceIn(0.05f, 1.0f)
            val argb = l.colorArgb.toInt()
            lR[i] = ((argb ushr 16) and 0xFF) / 255f
            lG[i] = ((argb ushr 8) and 0xFF) / 255f
            lB[i] = (argb and 0xFF) / 255f
        }

        val out = IntArray(n)
        val ambient = config.ambientLevel.coerceIn(0.15f, 1.45f)
        val depthSplit = config.depthSplit.coerceIn(0.10f, 0.90f)
        val aspect = width.toFloat() / max(1, height).toFloat()
        val invW = 1f / max(1, width - 1).toFloat()
        val invH = 1f / max(1, height - 1).toFloat()
        val dMaxX = (depthW - 1).coerceAtLeast(0)
        val dMaxY = (depthH - 1).coerceAtLeast(0)
        val inv255 = 1f / 255f

        val typePoint = RelightLightType.POINT_3D.ordinal
        val typeSpot = RelightLightType.SPOTLIGHT.ordinal
        val typeDir = RelightLightType.DIRECTIONAL.ordinal
        val typeRim = RelightLightType.RIM.ordinal

        val zoneFg = RelightTargetZone.FOREGROUND.ordinal
        val zoneBg = RelightTargetZone.BACKGROUND.ordinal

        for (y in 0 until height) {
            val v = y * invH
            val dyF = v * dMaxY
            val dy0 = dyF.toInt().coerceIn(0, dMaxY)
            val dy1 = min(dMaxY, dy0 + 1)
            val wy = dyF - dy0
            val dRow0 = dy0 * depthW
            val dRow1 = dy1 * depthW
            val rowOff = y * width

            for (x in 0 until width) {
                val u = x * invW
                val dxF = u * dMaxX
                val dx0 = dxF.toInt().coerceIn(0, dMaxX)
                val dx1 = min(dMaxX, dx0 + 1)
                val wx = dxF - dx0

                // Bilinear depth interpolation
                val z00 = depth01[dRow0 + dx0]
                val z10 = depth01[dRow0 + dx1]
                val z01 = depth01[dRow1 + dx0]
                val z11 = depth01[dRow1 + dx1]
                val zTop = z00 + (z10 - z00) * wx
                val zBot = z01 + (z11 - z01) * wx
                val pz = zTop + (zBot - zTop) * wy

                // Nearest-bilinear normal sample (normals are already smoothed on depth grid)
                val nBase = (dRow0 + dx0) * 3
                val nx = normals[nBase]
                val ny = normals[nBase + 1]
                val nz = normals[nBase + 2]

                // Smoothstep foreground mask (1 = subject/closer, 0 = background/farther)
                val fgMask = smoothstep(depthSplit - 0.11f, depthSplit + 0.11f, pz)

                var diffR = ambient
                var diffG = ambient
                var diffB = ambient
                var addR = 0f
                var addG = 0f
                var addB = 0f

                for (li in 0 until lightCount) {
                    val zoneMask = when (lZone[li]) {
                        zoneFg -> fgMask
                        zoneBg -> 1f - fgMask
                        else -> 1f
                    }
                    if (zoneMask < 0.002f) continue

                    val lx = lX[li]
                    val ly = lY[li]
                    // Place virtual light slightly proud of foreground depth (0.30..1.75) in physical Z space
                    val lz = lZ[li] * 1.10f + 0.22f
                    val intensity = lInt[li]
                    val radius = lRad[li]
                    val soft = lSoft[li]

                    val diffuseFactor: Float
                    val specRimFactor: Float

                    when (lType[li]) {
                        typeDir -> {
                            // Directional studio/sun light pointing from handle toward scene center
                            val dirX = (lx - 0.5f) * aspect
                            val dirY = (ly - 0.5f)
                            val dirZ = (lz - 0.45f).coerceAtLeast(0.18f)
                            val invL = 1f / sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ)
                            val dnx = dirX * invL
                            val dny = dirY * invL
                            val dnz = dirZ * invL

                            val wrap = 0.20f + soft * 0.40f
                            val ndotl = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)
                            // Gentle position falloff so dragging direction shifts beam center naturally
                            val gdx = (u - lx) * aspect
                            val gdy = (v - ly)
                            val gentleDist = 1f / (1f + (gdx * gdx + gdy * gdy) / max(0.35f, radius * radius * 2.2f))

                            // Half-vector Blinn-Phong specular
                            val hx = dnx
                            val hy = dny
                            val hz = dnz + 1f
                            val invHLen = 1f / sqrt(hx * hx + hy * hy + hz * hz)
                            val ndoth = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f) * invHLen
                            val spec = ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * (0.28f * (1.1f - soft * 0.5f))

                            diffuseFactor = ndotl * gentleDist * intensity * zoneMask
                            specRimFactor = spec * gentleDist * intensity * zoneMask
                        }

                        typeRim -> {
                            // Grazing-angle 3D rim/contour neon light hugging cheeks, hair & shoulders
                            val vx = (lx - u) * aspect
                            val vy = (ly - v)
                            val vz = (lz - pz) * 0.50f
                            val distSq = vx * vx + vy * vy + vz * vz
                            val dist = sqrt(distSq).coerceAtLeast(0.001f)
                            val invD = 1f / dist
                            val dnx = vx * invD
                            val dny = vy * invD
                            val dnz = vz * invD

                            val atten = smoothAttenuation(dist, radius * 1.15f)
                            val grazing = (1f - nz).coerceIn(0f, 1f)
                            val edgeFresnel = (grazing * 2.2f).coerceIn(0f, 1f).pow(1.30f)
                            val sideAlign = ((nx * dnx + ny * dny + 0.35f) / 1.35f).coerceIn(0f, 1f)
                            val frontWrap = ((nx * dnx + ny * dny + nz * dnz + 0.2f) / 1.2f).coerceIn(0f, 1f)

                            val rimTerm = (edgeFresnel * sideAlign * 1.45f + frontWrap * 0.35f) * atten * intensity * zoneMask
                            diffuseFactor = rimTerm * 0.85f
                            specRimFactor = rimTerm * 0.48f
                        }

                        typeSpot -> {
                            // Focused studio spotlight with dramatic contrast & crisp beam edge
                            val vx = (lx - u) * aspect
                            val vy = (ly - v)
                            val vz = (lz - pz) * 0.45f
                            val dist2D = sqrt(vx * vx + vy * vy)
                            val dist3D = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(0.001f)
                            val invD = 1f / dist3D
                            val dnx = vx * invD
                            val dny = vy * invD
                            val dnz = vz * invD

                            val spotEdge = 1f - smoothstep(radius * (0.35f + soft * 0.35f), radius * 1.05f, dist2D)
                            val zFalloff = 1f / (1f + vz * vz * 1.1f)
                            val wrap = 0.14f + soft * 0.28f
                            val ndotl = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)

                            val hx = dnx
                            val hy = dny
                            val hz = dnz + 1f
                            val invHLen = 1f / sqrt(hx * hx + hy * hy + hz * hz)
                            val ndoth = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f) * invHLen
                            val spec = ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * 0.35f

                            val beam = spotEdge * zFalloff * intensity * zoneMask
                            diffuseFactor = ndotl * beam * 1.20f
                            specRimFactor = spec * beam
                        }

                        else -> {
                            // POINT_3D: Realistic 3D virtual studio bulb with X, Y, Z distance & wrapped diffuse
                            val vx = (lx - u) * aspect
                            val vy = (ly - v)
                            val vz = (lz - pz) * 0.50f
                            val dist = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(0.001f)
                            val invD = 1f / dist
                            val dnx = vx * invD
                            val dny = vy * invD
                            val dnz = vz * invD

                            val atten = smoothAttenuation(dist, radius)
                            val wrap = 0.18f + soft * 0.40f
                            val ndotl = ((nx * dnx + ny * dny + nz * dnz + wrap) / (1f + wrap)).coerceIn(0f, 1f)

                            // Soft Blinn-Phong specular highlight on skin/eyes/surfaces
                            val hx = dnx
                            val hy = dny
                            val hz = dnz + 1f
                            val invHLen = 1f / sqrt(hx * hx + hy * hy + hz * hz)
                            val ndoth = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f) * invHLen
                            val spec = ndoth * ndoth * ndoth * ndoth * ndoth * ndoth * (0.28f * (1.1f - soft * 0.45f))

                            val power = atten * intensity * zoneMask
                            diffuseFactor = ndotl * power
                            specRimFactor = spec * power
                        }
                    }

                    val cr = lR[li]
                    val cg = lG[li]
                    val cb = lB[li]
                    diffR += cr * diffuseFactor
                    diffG += cg * diffuseFactor
                    diffB += cb * diffuseFactor
                    addR += cr * specRimFactor
                    addG += cg * specRimFactor
                    addB += cb * specRimFactor
                }

                val c = basePixels[rowOff + x]
                val a = c and (0xFF shl 24)
                val sr = ((c ushr 16) and 0xFF) * inv255
                val sg = ((c ushr 8) and 0xFF) * inv255
                val sb = (c and 0xFF) * inv255

                // Linear-inspired multiplicative lighting + subtle specular/rim bloom + soft-shoulder filmic rolloff
                val outR = softShoulderToneMap(sr * diffR + addR * 0.32f)
                val outG = softShoulderToneMap(sg * diffG + addG * 0.32f)
                val outB = softShoulderToneMap(sb * diffB + addB * 0.32f)

                val ir = (outR * 255f + 0.5f).toInt().coerceIn(0, 255)
                val ig = (outG * 255f + 0.5f).toInt().coerceIn(0, 255)
                val ib = (outB * 255f + 0.5f).toInt().coerceIn(0, 255)
                out[rowOff + x] = a or (ir shl 16) or (ig shl 8) or ib
            }
        }
        return out
    }

    /**
     * Smoothly compresses bright highlights above 0.80 so multiple overlapping 3D lights
     * produce cinematic luminous glow instead of harsh digital clipping.
     */
    fun softShoulderToneMap(x: Float): Float {
        if (x <= 0f) return 0f
        if (x <= 0.78f) return x
        val excess = x - 0.78f
        return (0.78f + 0.22f * (excess / (excess + 0.22f))).coerceAtMost(1f)
    }

    private fun smoothAttenuation(dist: Float, radius: Float): Float {
        val r = radius.coerceAtLeast(0.10f)
        val ratio = (dist / r).coerceIn(0f, 1f)
        val window = (1f - ratio * ratio)
        return (window * window) / (1f + 1.85f * dist * dist)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = (edge1 - edge0).takeIf { abs(it) > 1e-5f } ?: 1e-5f
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Fast separable 3D depth-aware background bokeh (portrait blur).
     * Blends blurred pixels smoothly onto background (z < depthSplit) while keeping the foreground crisp!
     */
    private fun applyDepthPortraitBlur(
        srcPixels: IntArray,
        w: Int,
        h: Int,
        depth01: FloatArray,
        depthW: Int,
        depthH: Int,
        depthSplit: Float,
        blurAmount: Float
    ): IntArray {
        val radius = (blurAmount.coerceIn(0f, 1f) * max(w, h) * 0.018f).roundToInt().coerceIn(2, 18)
        val blurred = fastSeparableBoxBlurArgb(srcPixels, w, h, radius)
        val out = IntArray(w * h)
        val dMaxX = (depthW - 1).coerceAtLeast(0)
        val dMaxY = (depthH - 1).coerceAtLeast(0)
        val invW = 1f / max(1, w - 1).toFloat()
        val invH = 1f / max(1, h - 1).toFloat()

        for (y in 0 until h) {
            val dy = (y * invH * dMaxY).roundToInt().coerceIn(0, dMaxY)
            val dRow = dy * depthW
            val row = y * w
            for (x in 0 until w) {
                val dx = (x * invW * dMaxX).roundToInt().coerceIn(0, dMaxX)
                val z = depth01[dRow + dx]
                val bgMix = (1f - smoothstep(depthSplit - 0.10f, depthSplit + 0.08f, z)) * blurAmount.coerceIn(0f, 1f)
                val idx = row + x
                if (bgMix < 0.01f) {
                    out[idx] = srcPixels[idx]
                } else {
                    val s = srcPixels[idx]
                    val b = blurred[idx]
                    val a = s and (0xFF shl 24)
                    val inv = 1f - bgMix
                    val r = (((s ushr 16) and 0xFF) * inv + ((b ushr 16) and 0xFF) * bgMix).roundToInt().coerceIn(0, 255)
                    val g = (((s ushr 8) and 0xFF) * inv + ((b ushr 8) and 0xFF) * bgMix).roundToInt().coerceIn(0, 255)
                    val bl = ((s and 0xFF) * inv + (b and 0xFF) * bgMix).roundToInt().coerceIn(0, 255)
                    out[idx] = a or (r shl 16) or (g shl 8) or bl
                }
            }
        }
        return out
    }

    private fun fastSeparableBoxBlurArgb(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val temp = IntArray(w * h)
        val dst = IntArray(w * h)
        val win = 2 * radius + 1

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val p = src[row + k.coerceIn(0, w - 1)]
                sr += (p ushr 16) and 0xFF
                sg += (p ushr 8) and 0xFF
                sb += p and 0xFF
            }
            for (x in 0 until w) {
                val a = src[row + x] and (0xFF shl 24)
                temp[row + x] = a or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                val pRem = src[row + (x - radius).coerceIn(0, w - 1)]
                val pAdd = src[row + (x + radius + 1).coerceIn(0, w - 1)]
                sr += ((pAdd ushr 16) and 0xFF) - ((pRem ushr 16) and 0xFF)
                sg += ((pAdd ushr 8) and 0xFF) - ((pRem ushr 8) and 0xFF)
                sb += (pAdd and 0xFF) - (pRem and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val p = temp[k.coerceIn(0, h - 1) * w + x]
                sr += (p ushr 16) and 0xFF
                sg += (p ushr 8) and 0xFF
                sb += p and 0xFF
            }
            for (y in 0 until h) {
                val idx = y * w + x
                val a = temp[idx] and (0xFF shl 24)
                dst[idx] = a or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                val pRem = temp[(y - radius).coerceIn(0, h - 1) * w + x]
                val pAdd = temp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                sr += ((pAdd ushr 16) and 0xFF) - ((pRem ushr 16) and 0xFF)
                sg += ((pAdd ushr 8) and 0xFF) - ((pRem ushr 8) and 0xFF)
                sb += (pAdd and 0xFF) - (pRem and 0xFF)
            }
        }
        return dst
    }
}
