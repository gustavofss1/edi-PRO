package com.edipro.desktop.media

import com.edipro.videoeditor.ai.Relight3DRenderer
import com.edipro.videoeditor.ai.RelightCachePolicy
import com.edipro.videoeditor.ai.RelightDepthCodec
import com.edipro.videoeditor.ai.RelightDepthField
import com.edipro.videoeditor.ai.RelightDepthGrid
import com.edipro.videoeditor.ai.RelightDepthOps
import com.edipro.videoeditor.ai.RelightParallelFor
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Desktop side of the 3D relight depth: PNG reading / writing with [RelightDepthCodec], caches of decoded grids and
 * prepared fields, and band-parallel rendering.
 */
object DesktopRelightDepth {

    private const val GRID_CACHE_BYTES = 64L * 1024L * 1024L
    private const val FIELD_CACHE_BYTES = 112L * 1024L * 1024L
    /**
     * Fields of video frames: each frame has its own guide, so they are rarely reused beyond the paused frame; a few
     * of them only (they used to fill the 112 MB cache during playback and export and stay in the heap).
     */
    private const val VIDEO_FIELD_CACHE_BYTES = 24L * 1024L * 1024L
    private const val BLEND_STEPS = 64
    private const val FALLBACK_LONG_SIDE = 192

    // ------------------------------------------------------------------ PNG I/O

    /**
     * Writes a normalized depth grid as a 16-bit depth PNG: an ordinary 8-bit RGB PNG with `R = hi, G = lo, B = hi`
     * ([RelightDepthCodec]).
     */
    fun writeDepthPng(depth01: FloatArray, width: Int, height: Int, target: File) {
        require(width > 0 && height > 0 && depth01.size >= width * height) { "Invalid depth grid" }
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, width, height, RelightDepthCodec.encodeToArgb(depth01), 0, width)
        target.parentFile?.mkdirs()
        if (!ImageIO.write(img, "png", target)) throw IllegalStateException("Sem codificador PNG para salvar a profundidade.")
    }

    /**
     * Decodes a depth PNG (new 16-bit RGB layout or legacy 8-bit gray) straight from the raster samples, so no colour
     * or gamma conversion can touch the values. Returns null when the file cannot be read.
     *
     * New maps decode exactly; legacy 8-bit gray maps (judged on the whole map) are rebuilt by the codec's whole-map
     * decoders so they do not render faceted up close (see `LegacyDepthReconstruction`).
     */
    fun readDepthPng(file: File): RelightDepthGrid? = readDepth(file)?.grid

    private fun readDepth(file: File): DecodedDepth? {
        val img = runCatching { ImageIO.read(file) }.getOrNull() ?: return null
        return decodeDepth(img)
    }

    /** See [readDepthPng]. */
    fun decodeDepthImage(img: BufferedImage): RelightDepthGrid? = decodeDepth(img)?.grid

    /** A decoded map and whether it was a legacy 8-bit gray one (rebuilt, so worth reading ahead). */
    private class DecodedDepth(val grid: RelightDepthGrid, val legacy: Boolean)

    private fun decodeDepth(img: BufferedImage): DecodedDepth? {
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) return null
        val raster = img.raster
        val bands = raster.numBands
        val n = w * h
        var legacy = false
        val values: FloatArray = when {
            img.colorModel is IndexColorModel -> {
                val px = IntArray(n)
                img.getRGB(0, 0, w, h, px, 0, w)
                legacy = RelightDepthCodec.isLegacyGray(px, n)
                RelightDepthCodec.decodeArgbGrid(px, w, h)
            }
            bands == 1 || bands == 2 -> {
                // Gray (+ alpha): the gray band carries the depth.
                val samples = IntArray(n)
                raster.getSamples(0, 0, w, h, 0, samples)
                val bits = raster.sampleModel.getSampleSize(0)
                if (bits > 8) {
                    FloatArray(n) { RelightDepthCodec.decodeGray16(samples[it]) }
                } else {
                    legacy = true
                    RelightDepthCodec.decodeGray8Grid(samples, w, h)
                }
            }
            else -> {
                val bits = raster.sampleModel.getSampleSize(0)
                val red = IntArray(n)
                raster.getSamples(0, 0, w, h, 0, red)
                if (bits > 8) {
                    // A true 16-bit RGB PNG (not written by the app): the red band is the value.
                    FloatArray(n) { RelightDepthCodec.decodeGray16(red[it]) }
                } else {
                    val green = IntArray(n)
                    raster.getSamples(0, 0, w, h, 1, green)
                    legacy = RelightDepthCodec.isLegacyGray(red, green, n)
                    RelightDepthCodec.decodePlanesGrid(red, green, w, h)
                }
            }
        }
        return DecodedDepth(RelightDepthGrid(w, h, values), legacy)
    }

    // ------------------------------------------------------------------ caches

    private class ByteLru<K, V>(private val maxBytes: Long, private val sizeOf: (V) -> Long) {
        private val map = LinkedHashMap<K, V>(32, 0.75f, true)
        private var bytes = 0L

        @Synchronized
        fun get(key: K): V? = map[key]

        @Synchronized
        fun put(key: K, value: V) {
            map.put(key, value)?.let { bytes -= sizeOf(it) }
            bytes += sizeOf(value)
            val it = map.entries.iterator()
            while (bytes > maxBytes && map.size > 1 && it.hasNext()) {
                val eldest = it.next()
                if (eldest.key == key) continue
                bytes -= sizeOf(eldest.value)
                it.remove()
            }
        }

        @Synchronized
        fun clear() {
            map.clear()
            bytes = 0L
        }
    }

    private data class GridKey(val path: String, val modified: Long, val length: Long)

    private data class FieldKey(
        val a: GridKey,
        val b: GridKey?,
        val blendStep: Int,
        val cropL: Int,
        val cropT: Int,
        val cropR: Int,
        val cropB: Int,
        val flipH: Boolean,
        val flipV: Boolean,
        val turns: Int,
        val sourceW: Int,
        val sourceH: Int,
        val width: Int,
        val height: Int,
        val relief: Int,
        val maxWorking: Int,
        val guideHash: Int
    )

    private data class FallbackKey(val width: Int, val height: Int, val relief: Int, val maxWorking: Int, val guideHash: Int)

    private val gridCache = ByteLru<GridKey, RelightDepthGrid>(GRID_CACHE_BYTES) { it.byteSize }
    private val fieldCache = ByteLru<Any, RelightDepthField>(FIELD_CACHE_BYTES) { it.byteSize }
    private val videoFieldCache = ByteLru<Any, RelightDepthField>(VIDEO_FIELD_CACHE_BYTES) { it.byteSize }

    /** Drops every cached grid and field (for example after a project is closed or an export ends). */
    fun clearCaches() {
        gridCache.clear()
        fieldCache.clear()
        videoFieldCache.clear()
    }

    /** Depth frames of a video analysis (`depth_00042.png`), as opposed to the one of a photo (`depth_photo.png`). */
    private fun isVideoDepthFrame(path: String): Boolean = !path.endsWith("depth_photo.png")

    private fun gridKey(path: String): GridKey? {
        val f = File(path)
        if (!f.isFile) return null
        return GridKey(f.absolutePath, f.lastModified(), f.length())
    }

    /**
     * True when [relight] says it has an analysed depth map but its file (photo) or its first analysed frame (video) is
     * not on disk any more: the light then falls back to an approximate relief until the depth is recalculated.
     * Only a file check, cheap enough for the inspector.
     */
    fun isAnalysedDepthMissing(relight: RelightData?): Boolean {
        if (relight == null || !relight.hasAiDepthMap) return false
        val path = relight.resolveDepthFramePath(0L) ?: return true
        return !File(path).isFile
    }

    /** Decoded depth grid of [path] (cached by path, modification time and size), or null when unreadable. */
    fun loadGrid(path: String): RelightDepthGrid? {
        val key = gridKey(path) ?: return null
        val grid = gridCache.get(key) ?: awaitReadAhead(key) ?: decodeAndCache(key) ?: return null
        File(key.path).parent?.let { if (it in legacyFolders) readAhead(key.path) }
        return grid
    }

    private fun decodeAndCache(key: GridKey): RelightDepthGrid? {
        val decoded = readDepth(File(key.path)) ?: return null
        gridCache.put(key, decoded.grid)
        val folder = File(key.path).parentFile
        markFolderUsed(folder)
        if (decoded.legacy && folder != null) legacyFolders.add(folder.absolutePath)
        return decoded.grid
    }

    // ------------------------------------------------------------------ legacy maps ahead of time

    /**
     * Folders of legacy 8-bit gray maps. Those are rebuilt when read (about 6-12 ms per video frame, see
     * `LegacyDepthReconstruction`), so while a legacy video plays or exports, the next frame's map is rebuilt ahead on
     * a background thread and the render thread finds it in the cache. New 16-bit maps are read as before.
     */
    private val legacyFolders = ConcurrentHashMap.newKeySet<String>()
    private val readingAhead = ConcurrentHashMap<String, Future<*>>()
    private val readAheadThread: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "edipro-depth-read-ahead").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
    }

    private fun readAhead(path: String) {
        val next = RelightDepthCodec.nextVideoFramePath(path) ?: return
        val key = gridKey(next) ?: return
        if (readingAhead.containsKey(key.path) || gridCache.get(key) != null) return
        val task = FutureTask<Unit> {
            try {
                if (gridCache.get(key) == null) decodeAndCache(key)
            } finally {
                readingAhead.remove(key.path)
            }
        }
        if (readingAhead.putIfAbsent(key.path, task) == null) readAheadThread.execute(task)
    }

    /** A map being rebuilt ahead is waited for instead of being rebuilt a second time on the render thread. */
    private fun awaitReadAhead(key: GridKey): RelightDepthGrid? {
        val task = readingAhead[key.path] ?: return gridCache.get(key)
        try {
            task.get()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (e: Exception) {
            // The render thread decodes the map itself.
        }
        return gridCache.get(key)
    }

    // ------------------------------------------------------------------ analysis cache housekeeping

    private val usedFolders = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Refreshes the time of an analysis folder the first time it is read in this session (see [RelightCachePolicy]). */
    private fun markFolderUsed(folder: File?) {
        if (folder == null) return
        if (usedFolders.add(folder.absolutePath)) runCatching { folder.setLastModified(System.currentTimeMillis()) }
    }

    /**
     * Removes leftovers of interrupted analyses and, above [budgetBytes], the least recently used analysis folders under
     * [root] (see [RelightCachePolicy]); [protectedNames] are never touched, nor any folder a saved project in
     * [projectsDir] still points at (its Luz 3D would silently fall back to the synthetic depth). Returns the number of
     * folders removed.
     */
    fun sweepAnalysisCache(
        root: File,
        protectedNames: Set<String>,
        budgetBytes: Long = RelightCachePolicy.DESKTOP_BUDGET_BYTES,
        nowMs: Long = System.currentTimeMillis(),
        projectsDir: File? = savedProjectsDir()
    ): Int {
        val folders = root.listFiles { f -> f.isDirectory } ?: return 0
        val inProjects = foldersUsedByProjects(folders.map { it.name }, projectsDir)
        if (inProjects.isNotEmpty()) return sweepAnalysisCache(root, protectedNames + inProjects, budgetBytes, nowMs, projectsDir = null)
        val entries = ArrayList<RelightCachePolicy.Entry>(folders.size)
        for (folder in folders) {
            var size = 0L
            var hasDepth = false
            folder.walkTopDown().forEach { f ->
                if (f.isFile) {
                    size += f.length()
                    if (!hasDepth && f.parentFile == folder && RelightCachePolicy.isDepthFrameName(f.name)) hasDepth = true
                }
            }
            val tmp = File(folder, RelightCachePolicy.TEMP_FOLDER_NAME)
            val finished = File(folder, RelightCachePolicy.COMPLETE_MARKER_NAME).isFile
            // Scratch frames without the completion marker: the analysis was cancelled or killed (regress E2E-7).
            val interrupted = hasDepth && tmp.isDirectory && !finished
            entries.add(RelightCachePolicy.Entry(folder.name, size, folder.lastModified(), hasDepth, interrupted))
            // A scratch folder left inside a finished analysis (the process died before deleting it).
            if (hasDepth && finished && folder.name !in protectedNames && tmp.isDirectory &&
                nowMs - tmp.lastModified() > RelightCachePolicy.STALE_INCOMPLETE_MS
            ) {
                val used = folder.lastModified()
                runCatching { tmp.deleteRecursively() }
                runCatching { folder.setLastModified(used) }
            }
        }
        val doomed = RelightCachePolicy.selectForDeletion(entries, nowMs, budgetBytes, protectedNames)
        var removed = 0
        for (name in doomed) {
            val f = File(root, name)
            if (runCatching { f.deleteRecursively() }.getOrDefault(false)) {
                removed++
                usedFolders.remove(f.absolutePath)
            }
        }
        return removed
    }

    /** Where the desktop app saves projects (the same place as DesktopPaths.projectsDir), without creating it. */
    private fun savedProjectsDir(): File? = runCatching {
        val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        val base = if (xdg != null) File(xdg) else File(System.getProperty("user.home") ?: ".", ".local/share")
        File(base, "EdiPRO/projects").takeIf { it.isDirectory }
    }.getOrNull()

    /**
     * Names among [folderNames] that a saved project (`*.json` in [projectsDir]) mentions, as a path segment of its
     * depth frames. A plain text search: cheap, and it never misses a reference because of a format change.
     */
    internal fun foldersUsedByProjects(folderNames: List<String>, projectsDir: File?): Set<String> {
        if (projectsDir == null || folderNames.isEmpty()) return emptySet()
        val files = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptySet()
        val left = folderNames.toMutableSet()
        val used = HashSet<String>()
        for (f in files) {
            if (left.isEmpty()) break
            val text = runCatching { f.readText() }.getOrNull() ?: continue
            val hit = left.filter { name -> text.contains("/$name/") || text.contains("/$name\"") || text.contains("\\$name") }
            used += hit
            left -= hit.toSet()
        }
        return used
    }

    /**
     * Raw depth for [request]: both frames decoded, blended in time and oriented like the picture. Null when the
     * first frame cannot be read (a missing second frame falls back to the first).
     */
    fun resolveGrid(request: RelightDepthRequest): RelightDepthGrid? {
        val a = loadGrid(request.pathA) ?: return null
        val blended = if (request.isBlended) {
            val b = loadGrid(request.pathB)
            if (b != null) RelightDepthOps.blend(a, b, quantizedBlend(request.blend)) else a
        } else {
            a
        }
        return RelightDepthOps.orient(
            grid = blended,
            crop = request.crop,
            flipH = request.flipHorizontal,
            flipV = request.flipVertical,
            rotateQuarterTurns = request.rotateQuarterTurns,
            sourceWidth = request.sourceWidth,
            sourceHeight = request.sourceHeight
        )
    }

    private fun quantizedBlend(t: Float): Float = (t.coerceIn(0f, 1f) * BLEND_STEPS).roundToInt() / BLEND_STEPS.toFloat()

    /**
     * Prepared field for relighting [guidePixels] (`width * height`, ARGB, already oriented) with the depth of
     * [request]. Cached: repainting the same frame (paused preview, zoom, slider drags) reuses it. Falls back to a
     * synthetic portrait depth when the request is null or its depth cannot be read.
     */
    fun preparedField(
        request: RelightDepthRequest?,
        guidePixels: IntArray,
        width: Int,
        height: Int,
        reliefStrength: Float,
        maxWorkingLongSide: Int = Relight3DRenderer.DEFAULT_MAX_WORKING_LONG_SIDE
    ): RelightDepthField {
        val reliefQ = (reliefStrength * 1000f).roundToInt()
        val guideHash = sampleHash(guidePixels, width, height)
        if (request != null) {
            val ka = gridKey(request.pathA)
            if (ka != null) {
                val kb = if (request.isBlended) gridKey(request.pathB) else null
                val crop = request.crop
                val key = FieldKey(
                    a = ka,
                    b = kb,
                    blendStep = if (kb != null) (request.blend.coerceIn(0f, 1f) * BLEND_STEPS).roundToInt() else 0,
                    cropL = (crop.left * 10000f).roundToInt(),
                    cropT = (crop.top * 10000f).roundToInt(),
                    cropR = (crop.right * 10000f).roundToInt(),
                    cropB = (crop.bottom * 10000f).roundToInt(),
                    flipH = request.flipHorizontal,
                    flipV = request.flipVertical,
                    turns = request.rotateQuarterTurns,
                    sourceW = request.sourceWidth,
                    sourceH = request.sourceHeight,
                    width = width,
                    height = height,
                    relief = reliefQ,
                    maxWorking = maxWorkingLongSide,
                    guideHash = guideHash
                )
                val cache = if (isVideoDepthFrame(request.pathA)) videoFieldCache else fieldCache
                cache.get(key)?.let { return it }
                val grid = resolveGrid(request)
                if (grid != null) {
                    val field = Relight3DRenderer.prepareDepthField(
                        grid.values, grid.width, grid.height, guidePixels, width, height, reliefStrength, maxWorkingLongSide,
                        parallel = fieldParallel
                    )
                    cache.put(key, field)
                    return field
                }
            }
        }
        val fbKey = FallbackKey(width, height, reliefQ, maxWorkingLongSide, guideHash)
        fieldCache.get(fbKey)?.let { return it }
        val field = fallbackField(guidePixels, width, height, reliefStrength, maxWorkingLongSide)
        fieldCache.put(fbKey, field)
        return field
    }

    /** Synthetic portrait depth (used before the AI analysis exists) turned into a field. */
    private fun fallbackField(
        guidePixels: IntArray,
        width: Int,
        height: Int,
        reliefStrength: Float,
        maxWorkingLongSide: Int
    ): RelightDepthField {
        val long = max(width, height)
        val s = min(1f, FALLBACK_LONG_SIDE.toFloat() / long)
        val dw = max(8, (width * s).roundToInt())
        val dh = max(8, (height * s).roundToInt())
        val smallPx = RelightDepthOps.grayThumbnail(guidePixels, width, height, dw, dh)
        val synth = Relight3DRenderer.synthesizeFallbackDepth(smallPx, dw, dh)
        return Relight3DRenderer.prepareDepthField(
            synth, dw, dh, null, width, height, reliefStrength, maxWorkingLongSide, parallel = fieldParallel
        )
    }

    /** Cheap content hash of ~1k pixels on a stride coprime with the width (cache key of prepared fields). */
    private fun sampleHash(px: IntArray, w: Int, h: Int): Int {
        val n = min(px.size, w * h)
        if (n <= 0) return 0
        var step = max(1, n / 1024)
        while (step > 1 && gcd(step, w) != 1) step++
        var hash = 31 * w + h
        var i = step / 2
        while (i < n) {
            hash = hash * 31 + px[i]
            i += step
        }
        return hash
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x
    }

    // ------------------------------------------------------------------ parallel rendering

    private const val POOL_THREAD_PREFIX = "edipro-relight-"
    private val threadIds = AtomicInteger()
    private val workers: Int = max(1, Runtime.getRuntime().availableProcessors())
    private val pool: ExecutorService = Executors.newFixedThreadPool(workers, ThreadFactory { r ->
        Thread(r, "$POOL_THREAD_PREFIX${threadIds.incrementAndGet()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    })

    /**
     * Runs the passes of [Relight3DRenderer.prepareDepthField] on the relight pool: the calling thread takes the first
     * chunk and waits for the others. From a pool thread everything runs inline (no task ever waits on its own pool).
     * The field is identical to a single-threaded one.
     */
    internal val fieldParallel = RelightParallelFor { tasks, body ->
        if (tasks <= 1 || workers <= 1 || Thread.currentThread().name.startsWith(POOL_THREAD_PREFIX)) {
            for (t in 0 until tasks) body(t)
        } else {
            val futures = ArrayList<Future<*>>(tasks - 1)
            for (t in 1 until tasks) futures.add(pool.submit(Callable { body(t) }))
            var failure: Throwable? = null
            try {
                body(0)
            } catch (t: Throwable) {
                failure = t
            }
            for (f in futures) {
                try {
                    f.get()
                } catch (t: Throwable) {
                    if (failure == null) failure = t.cause ?: t
                }
            }
            failure?.let { throw it }
        }
    }

    /**
     * Relights [srcPixels] with [field] using every core: the frame is split in row bands rendered concurrently
     * (bit-identical to a single-threaded render).
     */
    fun relightParallel(
        srcPixels: IntArray,
        width: Int,
        height: Int,
        field: RelightDepthField,
        config: RelightData,
        localOutputTimeMs: Long,
        lightsOnly: Boolean = false
    ): IntArray {
        val n = width * height
        val dst = srcPixels.copyOf()
        if (n <= 0 || !config.enabled) return dst
        val bands = if (workers <= 1 || n < 64 * 1024) 1 else min(workers * 2, max(1, height / 16))
        if (bands <= 1) {
            Relight3DRenderer.relightRowsInto(dst, srcPixels, width, height, field, config, localOutputTimeMs, lightsOnly, 0, height)
            return dst
        }
        val futures = ArrayList<Future<*>>(bands)
        for (b in 0 until bands) {
            val r0 = (height.toLong() * b / bands).toInt()
            val r1 = (height.toLong() * (b + 1) / bands).toInt()
            if (r1 <= r0) continue
            futures.add(pool.submit(Callable {
                Relight3DRenderer.relightRowsInto(dst, srcPixels, width, height, field, config, localOutputTimeMs, lightsOnly, r0, r1)
            }))
        }
        var failure: Throwable? = null
        for (f in futures) {
            try {
                f.get()
            } catch (t: Throwable) {
                if (failure == null) failure = t.cause ?: t
            }
        }
        failure?.let { throw it }
        return dst
    }
}
