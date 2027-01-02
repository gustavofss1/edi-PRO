package com.edipro.desktop.ai

import com.edipro.desktop.platform.DesktopPaths
import com.edipro.videoeditor.ai.AtomicHttpDownloader
import com.edipro.videoeditor.model.AiModelStatus
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.FaceDetectorModelVariant
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SileroVadModelVariant
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.WhisperModelVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Unified offline Hugging Face ONNX model cache for EdiPRO Desktop (Zorin OS / Linux / macOS).
 * Stores all models under `~/.local/share/EdiPRO/models/` using atomic `.part` downloads.
 */
class DesktopModelManager(
    val modelsRoot: File = DesktopPaths.modelsDir
) {
    init {
        modelsRoot.mkdirs()
    }

    companion object {
        const val MOSSFORMER_URL =
            "https://huggingface.co/ipsilondev/MossFormer2-SE-48K-ONNX/resolve/main/model.onnx?download=true"
        const val MOSSFORMER_FILE = "mossformer2_se_48k_int8.onnx"
        const val MOSSFORMER_MIN_BYTES = 50L * 1024L * 1024L
        const val MOSSFORMER_EXPECTED_MB = 94.3f

        /** Bundled MediaPipe hand models (classpath resources, see `models/hand/NOTICE.txt`). */
        const val HAND_PALM_RESOURCE = "models/hand/palm_detection_full.onnx"
        const val HAND_LANDMARK_RESOURCE = "models/hand/hand_landmark_full.onnx"
        const val HAND_PALM_BYTES = 2_299_041L
        const val HAND_LANDMARK_BYTES = 5_450_530L

        /** Shown when the bundled hand models are missing or damaged (a broken installation). */
        const val HAND_MODELS_MISSING_MESSAGE =
            "Os modelos de mãos não foram encontrados nesta instalação. Reinstale o EdiPRO Studio."

        private fun resourceLength(path: String): Long {
            val url = DesktopModelManager::class.java.classLoader.getResource(path) ?: return -1L
            return runCatching {
                val conn = url.openConnection()
                conn.useCaches = false
                val len = conn.contentLengthLong
                runCatching { conn.getInputStream().close() }
                len
            }.getOrDefault(-1L)
        }

        private fun readResource(path: String, expectedBytes: Long): ByteArray {
            val stream = DesktopModelManager::class.java.classLoader.getResourceAsStream(path)
                ?: throw IllegalStateException(HAND_MODELS_MISSING_MESSAGE)
            val bytes = stream.use { it.readBytes() }
            if (bytes.size.toLong() != expectedBytes) throw IllegalStateException(HAND_MODELS_MISSING_MESSAGE)
            return bytes
        }
    }

    // ---- File resolvers ----

    fun mossFormerFile(): File = File(modelsRoot, MOSSFORMER_FILE)

    fun scNetFile(variant: ScNetModelVariant): File =
        File(File(modelsRoot, "scnet").apply { mkdirs() }, variant.fileName)

    fun bgRemovalFile(variant: BgRemovalModelVariant): File =
        File(File(modelsRoot, "bg_removal").apply { mkdirs() }, variant.fileName)

    fun rifeFile(variant: RifeModelVariant): File =
        File(File(modelsRoot, "rife").apply { mkdirs() }, variant.fileName)

    fun relightDepthFile(variant: RelightDepthModelVariant): File =
        File(File(modelsRoot, "relight_depth").apply { mkdirs() }, variant.fileName)

    fun whisperDir(variant: WhisperModelVariant): File =
        File(modelsRoot, variant.folderName).apply { mkdirs() }

    fun whisperEncoderFile(variant: WhisperModelVariant): File =
        File(whisperDir(variant), "encoder_quantized.onnx")

    fun whisperDecoderFile(variant: WhisperModelVariant): File =
        File(whisperDir(variant), "decoder_quantized.onnx")

    fun whisperVocabFile(variant: WhisperModelVariant): File =
        File(whisperDir(variant), "vocab.json")

    fun sileroVadFile(variant: SileroVadModelVariant = SileroVadModelVariant.SILERO_VAD_V5): File =
        File(File(modelsRoot, "silero_vad").apply { mkdirs() }, variant.fileName)

    fun superResFile(variant: SuperResModelVariant): File =
        File(File(modelsRoot, "super_resolution").apply { mkdirs() }, variant.fileName)

    fun yuNetFile(variant: FaceDetectorModelVariant = FaceDetectorModelVariant.YUNET_2023MAR): File =
        File(File(modelsRoot, "face_detector").apply { mkdirs() }, variant.fileName)

    // ---- Readiness checks ----

    fun isMossFormerReady(): Boolean = mossFormerFile().let { it.exists() && it.length() >= MOSSFORMER_MIN_BYTES }
    fun isScNetReady(v: ScNetModelVariant): Boolean = scNetFile(v).let { it.exists() && it.length() >= v.minValidBytes }
    fun isBgRemovalReady(v: BgRemovalModelVariant): Boolean = bgRemovalFile(v).let { it.exists() && it.length() >= v.minValidBytes }
    fun isRifeReady(v: RifeModelVariant): Boolean = rifeFile(v).let { it.exists() && it.length() >= v.minValidBytes }
    fun isRelightDepthReady(v: RelightDepthModelVariant): Boolean = relightDepthFile(v).let { it.exists() && it.length() >= v.minValidBytes }
    fun isSileroVadReady(v: SileroVadModelVariant = SileroVadModelVariant.SILERO_VAD_V5): Boolean =
        sileroVadFile(v).let { it.exists() && it.length() >= v.minValidBytes }
    fun isSuperResReady(v: SuperResModelVariant): Boolean = superResFile(v).let { it.exists() && it.length() >= v.minValidBytes }
    fun isYuNetReady(v: FaceDetectorModelVariant = FaceDetectorModelVariant.YUNET_2023MAR): Boolean =
        yuNetFile(v).let { it.exists() && it.length() >= v.minValidBytes }

    fun isWhisperReady(v: WhisperModelVariant): Boolean {
        val enc = whisperEncoderFile(v)
        val dec = whisperDecoderFile(v)
        val voc = whisperVocabFile(v)
        return enc.exists() && enc.length() >= v.minEncoderBytes &&
            dec.exists() && dec.length() >= v.minDecoderBytes &&
            voc.exists() && voc.length() >= 400_000L
    }

    fun statusOfSingle(file: File, minBytes: Long): AiModelStatus {
        return if (file.exists() && file.length() >= minBytes) AiModelStatus.Ready else AiModelStatus.NotDownloaded
    }

    fun whisperStatus(v: WhisperModelVariant): AiModelStatus {
        return if (isWhisperReady(v)) AiModelStatus.Ready else AiModelStatus.NotDownloaded
    }

    // ---- Bundled hand models (no download: they ship inside the app) ----

    /** True when both hand models are on the classpath with their exact sizes. */
    fun isHandTrackerReady(): Boolean =
        resourceLength(HAND_PALM_RESOURCE) == HAND_PALM_BYTES &&
            resourceLength(HAND_LANDMARK_RESOURCE) == HAND_LANDMARK_BYTES

    /** Always [AiModelStatus.Ready] in a good installation; an error (never "download") when the files are missing. */
    fun handTrackerStatus(): AiModelStatus =
        if (isHandTrackerReady()) AiModelStatus.Ready else AiModelStatus.Error(HAND_MODELS_MISSING_MESSAGE)

    /** Bytes of the palm detector, for `OrtEnvironment.createSession(bytes, options)`. Throws when it is missing. */
    fun handPalmModelBytes(): ByteArray = readResource(HAND_PALM_RESOURCE, HAND_PALM_BYTES)

    /** Bytes of the hand landmark model. Throws when it is missing. */
    fun handLandmarkModelBytes(): ByteArray = readResource(HAND_LANDMARK_RESOURCE, HAND_LANDMARK_BYTES)

    // ---- Downloads ----

    suspend fun downloadMossFormer(onProgress: (Float, Float, Float) -> Unit): Result<File> =
        AtomicHttpDownloader.downloadFile(
            url = MOSSFORMER_URL,
            target = mossFormerFile(),
            minValidBytes = MOSSFORMER_MIN_BYTES,
            expectedMb = MOSSFORMER_EXPECTED_MB,
            onProgress = onProgress
        )

    suspend fun downloadScNet(v: ScNetModelVariant, onProgress: (Float, Float, Float) -> Unit): Result<File> =
        AtomicHttpDownloader.downloadFile(
            url = v.downloadUrl,
            target = scNetFile(v),
            minValidBytes = v.minValidBytes,
            expectedMb = v.expectedSizeMb,
            onProgress = onProgress
        )

    suspend fun downloadBgRemoval(v: BgRemovalModelVariant, onProgress: (Float, Float, Float) -> Unit): Result<File> =
        AtomicHttpDownloader.downloadFile(
            url = v.downloadUrl,
            target = bgRemovalFile(v),
            minValidBytes = v.minValidBytes,
            expectedMb = v.expectedSizeMb,
            onProgress = onProgress
        )

    suspend fun downloadRife(v: RifeModelVariant, onProgress: (Float, Float, Float) -> Unit): Result<File> =
        AtomicHttpDownloader.downloadFile(
            url = v.downloadUrl,
            target = rifeFile(v),
            minValidBytes = v.minValidBytes,
            expectedMb = v.expectedSizeMb,
            onProgress = onProgress
        )

    suspend fun downloadRelightDepth(v: RelightDepthModelVariant, onProgress: (Float, Float, Float) -> Unit): Result<File> =
        AtomicHttpDownloader.downloadFile(
            url = v.downloadUrl,
            target = relightDepthFile(v),
            minValidBytes = v.minValidBytes,
            expectedMb = v.expectedSizeMb,
            onProgress = onProgress
        )

    suspend fun downloadSileroVad(
        v: SileroVadModelVariant = SileroVadModelVariant.SILERO_VAD_V5,
        onProgress: (Float, Float, Float) -> Unit
    ): Result<File> = AtomicHttpDownloader.downloadFile(
        url = v.downloadUrl,
        target = sileroVadFile(v),
        minValidBytes = v.minValidBytes,
        expectedMb = v.expectedSizeMb,
        onProgress = onProgress
    )

    suspend fun downloadSuperRes(v: SuperResModelVariant, onProgress: (Float, Float, Float) -> Unit): Result<File> =
        AtomicHttpDownloader.downloadFile(
            url = v.downloadUrl,
            target = superResFile(v),
            minValidBytes = v.minValidBytes,
            expectedMb = v.expectedSizeMb,
            onProgress = onProgress
        )

    suspend fun downloadYuNet(
        v: FaceDetectorModelVariant = FaceDetectorModelVariant.YUNET_2023MAR,
        onProgress: (Float, Float, Float) -> Unit
    ): Result<File> = AtomicHttpDownloader.downloadFile(
        url = v.downloadUrl,
        target = yuNetFile(v),
        minValidBytes = v.minValidBytes,
        expectedMb = v.expectedSizeMb,
        onProgress = onProgress
    )

    suspend fun downloadWhisper(
        v: WhisperModelVariant,
        onProgress: (Float, Float, Float) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (isWhisperReady(v)) {
            onProgress(1f, v.expectedTotalMb, v.expectedTotalMb)
            return@withContext Result.success(Unit)
        }
        val items = listOf(
            Triple(v.vocabUrl, whisperVocabFile(v), 400_000L),
            Triple(v.encoderUrl, whisperEncoderFile(v), v.minEncoderBytes),
            Triple(v.decoderUrl, whisperDecoderFile(v), v.minDecoderBytes)
        )
        val totalExpectedBytes = (v.expectedTotalMb * 1024f * 1024f).toLong().coerceAtLeast(1L)
        var completedBefore = 0L

        for ((url, target, minBytes) in items) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (target.exists() && target.length() >= minBytes) {
                completedBefore += target.length()
                val p = (completedBefore.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0f, 0.99f)
                onProgress(p, completedBefore / (1024f * 1024f), v.expectedTotalMb)
                continue
            }
            val r = AtomicHttpDownloader.downloadFile(
                url = url,
                target = target,
                minValidBytes = minBytes,
                expectedMb = minBytes / (1024f * 1024f)
            ) { _, dlMb, _ ->
                val soFar = completedBefore + (dlMb * 1024f * 1024f).toLong()
                val p = (soFar.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0f, 0.99f)
                onProgress(p, soFar / (1024f * 1024f), v.expectedTotalMb)
            }
            if (r.isFailure) return@withContext Result.failure(r.exceptionOrNull()!!)
            completedBefore += target.length()
        }

        val finalMb = completedBefore / (1024f * 1024f)
        onProgress(1f, finalMb, max(finalMb, v.expectedTotalMb))
        Result.success(Unit)
    }
}
