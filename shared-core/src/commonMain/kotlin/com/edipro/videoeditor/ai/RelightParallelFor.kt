package com.edipro.videoeditor.ai

/**
 * Optional parallel runner for the relight depth-field builder ([Relight3DRenderer.prepareDepthField]).
 *
 * [run] must call `body(task)` exactly once for every task in `0 until tasks`, possibly on several threads, and return
 * only when all of them have finished (rethrowing the first failure, if any). Tasks always write disjoint parts of the
 * output, so no extra synchronisation is needed. Platforms pass their thread pool; `null` means "run sequentially".
 * The result is bit-identical whichever runner is used.
 */
fun interface RelightParallelFor {
    fun run(tasks: Int, body: (Int) -> Unit)
}
