package com.edipro.videoeditor.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android side of the 3D relight depth: 16-bit depth PNGs ([RelightDepthCodec]), caches of decoded grids and prepared
 * fields (the preview repaints the same frame many times), and band-parallel rendering on the big cores.
 */
object AndroidRelightDepth {

    private const val GRID_CACHE_BYTES = 24L * 1024L * 1024L
    private const val FIELD_CACHE_BYTES = 40L * 1024L * 1024L
    private const val BLEND_STEPS = 64
    private const val FALLBACK_LONG_SIDE = 160

    /** Working-field cap on Android (long side): enough for 1080p exports, lighter on phone memory. */
    const val MAX_WORKING_LONG_SIDE = 1024

    // ------------------------------------------------------------------ PNG I/O

    /** Writes a normalized depth grid as an 8-bit RGBA PNG carrying 16-bit depth (`R = hi, G = lo, B = hi`). */
    fun writeDepthPng(depth01: FloatArray, width: Int, height: Int, file: File) {
        require(width > 0 && height > 0 && depth01.size >= width * height) { "Invalid depth grid" }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bmp.setPixels(RelightDepthCodec.encodeToArgb(depth01), 0, width, 0, 0, width, height)
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { fos ->
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    throw IllegalStateException("Não foi possível salvar o mapa de profundidade.")
                }
            }
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Decodes a depth PNG: the 16-bit layout exactly; a legacy 8-bit gray map (judged on the whole map) is rebuilt by
     * [RelightDepthCodec.decodeArgbGrid] so it does not render faceted up close.
     */
    fun readDepthPng(path: String): RelightDepthGrid? = decodeDepthFile(path)?.grid

    private class DecodedDepth(val grid: RelightDepthGrid, val legacy: Boolean)

    private fun decodeDepthFile(path: String): DecodedDepth? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val bmp = runCatching { BitmapFactory.decodeFile(path, opts) }.getOrNull() ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return null
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            DecodedDepth(RelightDepthGrid(w, h, RelightDepthCodec.decodeArgbGrid(px, w, h)), RelightDepthCodec.isLegacyGray(px, w * h))
        } finally {
            bmp.recycle()
        }
    }

    // ------------------------------------------------------------------ caches

    private class ByteLru<K, V>(private val maxBytes: Long, private val sizeOf: (V) -> Long) {
        private val map = LinkedHashMap<K, V>(16, 0.75f, true)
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
        val crop: Long,
        val orientation: Int,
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

    /** Frees every cached grid and field (low-memory callbacks). */
    fun clearCaches() {
        gridCache.clear()
        fieldCache.clear()
    }

    private fun gridKey(path: String): GridKey? {
        val f = File(path)
        if (!f.isFile) return null
        return GridKey(f.absolutePath, f.lastModified(), f.length())
    }

    /** Decoded grid of [path], cached by path, modification time and size. */
    fun loadGrid(path: String): RelightDepthGrid? {
        val key = gridKey(path) ?: return null
        val grid = gridCache.get(key) ?: awaitReadAhead(key) ?: decodeAndCache(key) ?: return null
        File(key.path).parent?.let { if (it in legacyFolders) readAhead(key.path) }
        return grid
    }

    private fun decodeAndCache(key: GridKey): RelightDepthGrid? {
        val decoded = decodeDepthFile(key.path) ?: return null
        gridCache.put(key, decoded.grid)
        val folder = File(key.path).parentFile
        markFolderUsed(folder)
        if (decoded.legacy && folder != null) legacyFolders.add(folder.absolutePath)
        return decoded.grid
    }

    // ------------------------------------------------------------------ legacy maps ahead of time

    /**
     * Folders of legacy 8-bit gray maps. Those are rebuilt when read (about 6-12 ms per video frame on a desktop core
     * and several times that on a phone, see [RelightDepthCodec.decodeArgbGrid]), so while a legacy video plays, the
     * next frame's map is rebuilt ahead on a background thread and the render thread finds it in the cache. Only the
     * first frame read is rebuilt on the render thread.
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
     * [root] (see [RelightCachePolicy]); [protectedNames] are never touched. Returns the number of folders removed.
     */
    fun sweepAnalysisCache(
        root: File,
        protectedNames: Set<String>,
        budgetBytes: Long = RelightCachePolicy.ANDROID_BUDGET_BYTES,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val folders = root.listFiles { f -> f.isDirectory } ?: return 0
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
            entries.add(RelightCachePolicy.Entry(folder.name, size, folder.lastModified(), hasDepth))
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

    /** Both frames of [request] decoded, blended in time and oriented like the picture. */
    fun resolveGrid(request: RelightDepthRequest): RelightDepthGrid? {
        val a = loadGrid(request.pathA) ?: return null
        val blended = if (request.isBlended) {
            loadGrid(request.pathB)?.let { RelightDepthOps.blend(a, it, quantizedBlend(request.blend)) } ?: a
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
     * Prepared (cached) field for relighting [guidePixels] with the depth of [request]; a synthetic portrait depth is
     * used when there is no readable depth yet, so the lights still respond before the analysis.
     */
    fun preparedField(
        request: RelightDepthRequest?,
        guidePixels: IntArray,
        width: Int,
        height: Int,
        reliefStrength: Float,
        maxWorkingLongSide: Int = MAX_WORKING_LONG_SIDE
    ): RelightDepthField {
        val reliefQ = (reliefStrength * 1000f).roundToInt()
        val guideHash = sampleHash(guidePixels, width, height)
        if (request != null) {
            val ka = gridKey(request.pathA)
            if (ka != null) {
                val kb = if (request.isBlended) gridKey(request.pathB) else null
                val c = request.crop
                val cropKey = ((c.left * 4095f).roundToInt().toLong() shl 36) or
                    ((c.top * 4095f).roundToInt().toLong() shl 24) or
                    ((c.right * 4095f).roundToInt().toLong() shl 12) or
                    (c.bottom * 4095f).roundToInt().toLong()
                val orientation = request.rotateQuarterTurns or
                    (if (request.flipHorizontal) 4 else 0) or
                    (if (request.flipVertical) 8 else 0)
                val key = FieldKey(
                    a = ka,
                    b = kb,
                    blendStep = if (kb != null) (request.blend.coerceIn(0f, 1f) * BLEND_STEPS).roundToInt() else 0,
                    crop = cropKey,
                    orientation = orientation,
                    sourceW = request.sourceWidth,
                    sourceH = request.sourceHeight,
                    width = width,
                    height = height,
                    relief = reliefQ,
                    maxWorking = maxWorkingLongSide,
                    guideHash = guideHash
                )
                fieldCache.get(key)?.let { return it }
                val grid = resolveGrid(request)
                if (grid != null) {
                    val field = Relight3DRenderer.prepareDepthField(
                        grid.values, grid.width, grid.height, guidePixels, width, height, reliefStrength, maxWorkingLongSide,
                        parallel = fieldParallel
                    )
                    fieldCache.put(key, field)
                    return field
                }
            }
        }
        val fbKey = FallbackKey(width, height, reliefQ, maxWorkingLongSide, guideHash)
        fieldCache.get(fbKey)?.let { return it }
        val long = max(width, height)
        val s = min(1f, FALLBACK_LONG_SIDE.toFloat() / long)
        val dw = max(8, (width * s).roundToInt())
        val dh = max(8, (height * s).roundToInt())
        val smallPx = RelightDepthOps.grayThumbnail(guidePixels, width, height, dw, dh)
        val synth = Relight3DRenderer.synthesizeFallbackDepth(smallPx, dw, dh)
        val field = Relight3DRenderer.prepareDepthField(
            synth, dw, dh, null, width, height, reliefStrength, maxWorkingLongSide, parallel = fieldParallel
        )
        fieldCache.put(fbKey, field)
        return field
    }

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
    private val workers: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    private val pool: ExecutorService by lazy {
        Executors.newFixedThreadPool(workers) { r ->
            Thread(r, "$POOL_THREAD_PREFIX${threadIds.incrementAndGet()}").apply { isDaemon = true }
        }
    }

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

    /** Relights [srcPixels] with [field] in parallel row bands (same pixels as a single-threaded render). */
    fun relightParallel(
        srcPixels: IntArray,
        width: Int,
        height: Int,
        field: RelightDepthField,
        config: RelightData,
        localOutputTimeMs: Long
    ): IntArray {
        val n = width * height
        val dst = srcPixels.copyOf()
        if (n <= 0 || !config.enabled) return dst
        val bands = if (workers <= 1 || n < 64 * 1024) 1 else min(workers * 2, max(1, height / 16))
        if (bands <= 1) {
            Relight3DRenderer.relightRowsInto(dst, srcPixels, width, height, field, config, localOutputTimeMs, false, 0, height)
            return dst
        }
        val futures = ArrayList<Future<*>>(bands)
        for (b in 0 until bands) {
            val r0 = (height.toLong() * b / bands).toInt()
            val r1 = (height.toLong() * (b + 1) / bands).toInt()
            if (r1 <= r0) continue
            futures.add(pool.submit(Callable {
                Relight3DRenderer.relightRowsInto(dst, srcPixels, width, height, field, config, localOutputTimeMs, false, r0, r1)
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
