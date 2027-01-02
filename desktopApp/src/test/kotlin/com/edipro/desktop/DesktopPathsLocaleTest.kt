package com.edipro.desktop

import com.edipro.desktop.platform.DesktopPaths
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Under the C/POSIX locale the JVM cannot write "í" in file names: the export folder must not become "V?deos". */
class DesktopPathsLocaleTest {

    @Test
    fun videosFolderFallsBackToAsciiWhenFileNamesCannotHoldTheAccent() {
        val home = Files.createTempDirectory("edipro_home").toFile()
        try {
            val utf8: (String) -> Boolean = { true }
            val ascii: (String) -> Boolean = { name -> name.all { it.code < 128 } }
            assertEquals(File(home, "Vídeos"), DesktopPaths.videosDirIn(home, utf8))
            assertEquals(File(home, "Videos"), DesktopPaths.videosDirIn(home, ascii))
            // An existing English folder is used either way; an existing "Vídeos" wins when it can be named.
            File(home, "Videos").mkdirs()
            assertEquals(File(home, "Videos"), DesktopPaths.videosDirIn(home, utf8))
            File(home, "Vídeos").mkdirs()
            assertEquals(File(home, "Vídeos"), DesktopPaths.videosDirIn(home, utf8))
            assertEquals(File(home, "Videos"), DesktopPaths.videosDirIn(home, ascii))
            // This JVM's own check agrees with its file-name charset.
            val jnu = System.getProperty("sun.jnu.encoding") ?: "UTF-8"
            assertEquals(java.nio.charset.Charset.forName(jnu).newEncoder().canEncode("Vídeos"), DesktopPaths.fileNamesCanHold("Vídeos"))
        } finally {
            home.deleteRecursively()
        }
    }
}
