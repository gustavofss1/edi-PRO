package com.edipro.videoeditor.ai

/**
 * Housekeeping of the relight analysis cache (one folder per analysis, `ai_relight/<clip>_<time>`).
 *
 * Every new analysis writes a new folder and old ones used to stay forever; a whole-clip analysis can take hundreds of
 * MB. The platforms list the folders, ask [selectForDeletion] which ones to remove and delete them:
 * - folders without any depth frame, or cut short ([Entry.interrupted]: crashed, cancelled or killed analyses), once
 *   they are older than [STALE_INCOMPLETE_MS];
 * - then, while the cache is above its budget, the least recently used folders, except the ones used in the last
 *   [KEEP_RECENT_MS] (the renderer refreshes a folder's time when it reads from it) and the protected ones.
 *
 * A removed folder is only a cache: a project that still points at it falls back to the synthetic depth until the clip
 * is analysed again.
 */
object RelightCachePolicy {

    /** Desktop budget of the whole relight cache. */
    const val DESKTOP_BUDGET_BYTES = 4L * 1024 * 1024 * 1024

    /** Android budget (the system may also clear the app cache on its own). */
    const val ANDROID_BUDGET_BYTES = 1536L * 1024 * 1024

    /** Folders used this recently are never removed to meet the budget. */
    const val KEEP_RECENT_MS = 3L * 24 * 60 * 60 * 1000

    /** A folder without depth frames older than this is a leftover of an interrupted analysis. */
    const val STALE_INCOMPLETE_MS = 6L * 60 * 60 * 1000

    /** Name of the scratch folder an analysis extracts its source frames into. */
    const val TEMP_FOLDER_NAME = "_tmp_src"

    /**
     * Empty file a video analysis writes into its folder when it finishes. A folder that still has its scratch folder
     * but no marker was cut short (cancelled, or the process was killed) even when it holds a few depth frames.
     */
    const val COMPLETE_MARKER_NAME = ".complete"

    /** Depth frames are named `depth_*.png` (`depth_photo.png`, `depth_00042.png`). */
    fun isDepthFrameName(name: String): Boolean = name.startsWith("depth_") && name.endsWith(".png")

    class Entry(
        val name: String,
        val sizeBytes: Long,
        val lastUsedMs: Long,
        val hasDepthFrames: Boolean,
        /** Cut short: scratch frames left and no [COMPLETE_MARKER_NAME]; removed like a folder without depth frames. */
        val interrupted: Boolean = false
    )

    /** Names of the folders to delete, oldest first. [protectedNames] (e.g. the folder being written) are kept. */
    fun selectForDeletion(
        entries: List<Entry>,
        nowMs: Long,
        budgetBytes: Long,
        protectedNames: Set<String> = emptySet(),
        keepRecentMs: Long = KEEP_RECENT_MS,
        staleIncompleteMs: Long = STALE_INCOMPLETE_MS
    ): List<String> {
        val doomed = ArrayList<String>()
        var total = 0L
        val complete = ArrayList<Entry>()
        for (e in entries) {
            if (e.name in protectedNames) {
                total += e.sizeBytes
                continue
            }
            if (!e.hasDepthFrames || e.interrupted) {
                if (nowMs - e.lastUsedMs > staleIncompleteMs) doomed.add(e.name) else total += e.sizeBytes
                continue
            }
            complete.add(e)
            total += e.sizeBytes
        }
        if (total <= budgetBytes) return doomed
        complete.sortWith(compareBy<Entry> { it.lastUsedMs }.thenBy { it.name })
        for (e in complete) {
            if (total <= budgetBytes) break
            if (nowMs - e.lastUsedMs <= keepRecentMs) break
            doomed.add(e.name)
            total -= e.sizeBytes
        }
        return doomed
    }
}
