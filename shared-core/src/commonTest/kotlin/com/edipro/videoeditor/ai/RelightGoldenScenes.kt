package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightLightKeyframe
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightPreset
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.VirtualLight3D
import kotlin.math.sqrt

/**
 * Fixed Luz 3D scenes lit only by lights a user can place (no [com.edipro.videoeditor.model.RelightNearField]) and a
 * 64-bit FNV-1a hash of every render: every preset, every light type and zone, keyframes, both render modes, an
 * analysed depth, a flat surface, a depth prepared on the fly and a render in bands. [RelightNearFieldTest] compares
 * them with the hashes the renderer gave before particle lights got their near field, so every Luz 3D light renders
 * to exactly the same pixels as before. Only public renderer calls are used.
 */
internal object RelightGoldenScenes {

    private const val W = 97
    private const val H = 73
    private const val DW = 19
    private const val DH = 13

    fun fnv(px: IntArray): Long {
        var h = -0x340d631b7bdddcdbL
        for (p in px) {
            for (k in 0 until 4) {
                h = h xor ((p ushr (k * 8)) and 0xFF).toLong()
                h *= 0x100000001b3L
            }
        }
        return h
    }

    /** A textured gradient with some transparent pixels (alpha must be kept). */
    fun image(w: Int = W, h: Int = H): IntArray {
        var seed = 0x2545F491L
        return IntArray(w * h) { i ->
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val n = ((seed ushr 33) % 41).toInt() - 20
            val x = i % w
            val y = i / w
            val base = 40 + (x * 120) / w + (y * 60) / h
            val r = (base + n).coerceIn(0, 255)
            val g = (base * 3 / 4 + n).coerceIn(0, 255)
            val b = (base / 2 + 30 + n).coerceIn(0, 255)
            val a = if ((x * 7 + y * 3) % 23 == 0) 0x80 else 0xFF
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    /** A dome-shaped subject in front of a far background. */
    fun depth(): FloatArray = FloatArray(DW * DH) { i ->
        val x = (i % DW) / (DW - 1f) - 0.5f
        val y = (i / DW) / (DH - 1f) - 0.55f
        (0.95f - sqrt(x * x * 2.2f + y * y * 1.4f) * 1.6f).coerceIn(0.05f, 0.95f)
    }

    private fun allTypeLights(count: Int): List<VirtualLight3D> {
        val types = RelightLightType.entries
        val zones = RelightTargetZone.entries
        return (0 until count).map { i ->
            VirtualLight3D(
                id = "l$i",
                type = types[i % types.size],
                targetZone = zones[i % zones.size],
                colorArgb = listOf(0xFFFFB46BL, 0xFF4FA8FFL, 0xFFFF2EA8L, 0xFFFFFFFFL, 0xFF00F0FFL)[i % 5],
                x = 0.1f + 0.8f * ((i * 37) % 11) / 10f,
                y = 0.1f + 0.8f * ((i * 53) % 7) / 6f,
                z = 0.3f + 0.1f * (i % 6),
                intensity = 0.6f + 0.25f * (i % 5),
                radius = 0.25f + 0.12f * (i % 7),
                softness = 0.2f + 0.1f * (i % 6)
            )
        }
    }

    fun configs(): Map<String, RelightData> {
        val out = LinkedHashMap<String, RelightData>()
        for (p in RelightPreset.entries) {
            out["preset_${p.name}"] = RelightData(
                ambientLevel = p.ambientLevel, depthSplit = p.depthSplit, reliefStrength = p.reliefStrength,
                portraitBlur = p.portraitBlur, lights = p.createLights().mapIndexed { i, l -> l.copy(id = "${p.name}-$i") }
            )
        }
        out["alltypes8"] = RelightData(ambientLevel = 0.6f, portraitBlur = 0.6f, lights = allTypeLights(8))
        out["alltypes5"] = RelightData(ambientLevel = 1.1f, reliefStrength = 1.6f, portraitBlur = 0f, lights = allTypeLights(5))
        for (type in RelightLightType.entries) {
            out["only_${type.name}"] = RelightData(
                portraitBlur = 0f,
                lights = listOf(
                    VirtualLight3D(
                        id = type.name, type = type, x = 0.62f, y = 0.35f, z = 0.55f, intensity = 1.9f, radius = 0.3f,
                        softness = 0.35f
                    )
                )
            )
        }
        // A light just outside the picture (culling edges) and a keyframed light.
        out["edge_and_keys"] = RelightData(
            portraitBlur = 0f,
            lights = listOf(
                VirtualLight3D(id = "edge", type = RelightLightType.POINT_3D, x = 1.08f, y = -0.05f, z = 0.4f, intensity = 2.2f, radius = 0.35f),
                VirtualLight3D(
                    id = "k", type = RelightLightType.POINT_3D, x = 0.2f, y = 0.3f, z = 0.6f, intensity = 1.4f, radius = 0.5f,
                    keyframes = listOf(
                        RelightLightKeyframe(0L, 0.2f, 0.3f, 0.6f, 1.4f, 0.5f),
                        RelightLightKeyframe(900L, 0.8f, 0.7f, 1.2f, 0.6f, 1.1f)
                    )
                )
            )
        )
        return out
    }

    /** (name, hash) of every render. */
    fun renders(): List<Pair<String, Long>> {
        val img = image()
        val depth = depth()
        val field = Relight3DRenderer.prepareDepthField(depth, DW, DH, img, W, H, 1.05f)
        val flat = Relight3DRenderer.flatDepthField(W, H)
        val out = ArrayList<Pair<String, Long>>()
        for ((name, cfg) in configs()) {
            for (t in longArrayOf(0L, 450L)) {
                for (lightsOnly in listOf(false, true)) {
                    val a = Relight3DRenderer.relightPixels(img, W, H, depth, DW, DH, cfg, t, preparedField = field, lightsOnly = lightsOnly)
                    out += "${name}_t${t}_depth_lo$lightsOnly" to fnv(a)
                    val b = Relight3DRenderer.relightPixels(img, W, H, FloatArray(0), 0, 0, cfg, t, preparedField = flat, lightsOnly = lightsOnly)
                    out += "${name}_t${t}_flat_lo$lightsOnly" to fnv(b)
                }
                out += "${name}_t${t}_onthefly" to fnv(Relight3DRenderer.relightPixels(img, W, H, depth, DW, DH, cfg, t))
                // Three bands into one frame.
                val banded = img.copyOf()
                val cuts = intArrayOf(0, 20, 51, H)
                for (k in 0 until 3) Relight3DRenderer.relightRowsInto(banded, img, W, H, field, cfg, t, lightsOnly = false, cuts[k], cuts[k + 1])
                out += "${name}_t${t}_bands" to fnv(banded)
                // The cache key of the Android preview.
                out += "${name}_t${t}_signature" to cfg.visualSignature(t).toLong()
            }
        }
        return out
    }
}
