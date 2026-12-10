package com.edipro.videoeditor.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

/**
 * Shared atomic HTTP model downloader for Hugging Face ONNX assets (Android & Desktop JVM).
 * Handles redirects, streams to `.part` before atomic rename, verifies minimum file size,
 * and supports cooperative coroutine cancellation.
 */
object AtomicHttpDownloader {

    suspend fun downloadFile(
        url: String,
        target: File,
        minValidBytes: Long,
        expectedMb: Float,
        onProgress: (progress: Float, downloadedMb: Float, totalMb: Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (target.exists() && target.length() >= minValidBytes) {
            val mb = target.length() / (1024f * 1024f)
            onProgress(1f, mb, max(mb, expectedMb))
            return@withContext Result.success(target)
        }
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "${target.name}.part")
        var conn: HttpURLConnection? = null
        try {
            conn = openFollowingRedirects(url)
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Falha HTTP ${conn.responseCode} ao baixar ${target.name}.")
            }
            val contentLen = conn.contentLengthLong.takeIf { it > 0L }
                ?: (expectedMb * 1024f * 1024f).toLong().coerceAtLeast(1L)
            val totalMb = contentLen / (1024f * 1024f)

            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastReport = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        copied += read
                        if (copied - lastReport >= 64 * 1024L) {
                            lastReport = copied
                            val p = (copied.toFloat() / contentLen.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(p, copied / (1024f * 1024f), totalMb)
                        }
                    }
                    out.flush()
                }
            }

            if (part.length() < minValidBytes) {
                part.delete()
                throw IllegalStateException("Download incompleto de ${target.name} (${part.length()} bytes).")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            val finalMb = target.length() / (1024f * 1024f)
            onProgress(1f, finalMb, max(finalMb, totalMb))
            Result.success(target)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            part.delete()
            throw ce
        } catch (t: Throwable) {
            part.delete()
            Result.failure(IllegalStateException(t.message ?: "Erro ao baixar ${target.name}."))
        } finally {
            conn?.disconnect()
        }
    }

    fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var url = initialUrl
        repeat(8) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "EdiPRO/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                url = URL(URL(url), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Muitos redirecionamentos ao baixar arquivo.")
    }
}
