package com.edipro.desktop

import com.edipro.desktop.platform.DesktopProjectRepository
import com.edipro.videoeditor.model.ProjectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Autosave, explicit saves and the project list run on different threads: saves of one project must never fail, leave
 * the file missing or half written, or let an older state overwrite a newer one.
 */
class DesktopProjectSaveRaceTest {

    @Test
    fun concurrentSavesOfOneProjectAreAtomicAndKeepTheNewest() {
        val dir = Files.createTempDirectory("edipro_save_race").toFile()
        try {
            val repo = DesktopProjectRepository(dir)
            val base = ProjectState(projectName = "v0")
            repo.saveProject(base)
            val errors = Collections.synchronizedList(ArrayList<Throwable>())
            val stop = AtomicBoolean(false)
            val go = CountDownLatch(1)
            val reader = thread {
                go.await()
                while (!stop.get()) {
                    runCatching {
                        val loaded = repo.loadProject(base.projectId)
                        if (loaded == null) errors.add(AssertionError("project file missing or unreadable during a save"))
                        repo.listProjects().let { if (it.size != 1) errors.add(AssertionError("list shows ${it.size} projects")) }
                    }.onFailure { errors.add(it) }
                }
            }
            // A second repository on the same folder (another part of the app) saves too.
            val other = DesktopProjectRepository(dir)
            val writers = (0 until 6).map { w ->
                thread {
                    go.await()
                    repeat(40) { k ->
                        runCatching { (if (w % 2 == 0) repo else other).saveProject(base.copy(projectName = "w$w-$k")) }
                            .onFailure { errors.add(it) }
                    }
                }
            }
            go.countDown()
            writers.forEach { it.join() }
            stop.set(true)
            reader.join()
            assertTrue("errors: ${errors.take(3)}", errors.isEmpty())
            // The last save wins, and no temporary file is left behind.
            repo.saveProject(base.copy(projectName = "final"))
            assertEquals("final", repo.loadProject(base.projectId)!!.projectName)
            assertEquals(listOf("${base.projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.json"), dir.list()!!.filter { !it.endsWith("_media") }.sorted())
        } finally {
            dir.deleteRecursively()
        }
    }
}
