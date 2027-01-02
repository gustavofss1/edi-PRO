package com.edipro.videoeditor.export

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

/**
 * The fallback rules of the export's premultiplied overlay mix: whatever fails (building the GL program, or
 * configuring and drawing frames mid-export), the export ends up on Media3's own overlay mix instead of failing.
 */
class PremultipliedMixFallbackTest {

    private class Source(
        override var premultipliedOutput: Boolean = false,
        override var premultipliedMixFailed: Boolean = false
    ) : PremultipliedOverlaySource

    /** Stands in for a Media3 program; [stock] = Media3's OverlayEffect program. */
    private data class Program(val stock: Boolean)

    /** Stands in for an ExportException; [frameProcessing] = ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED. */
    private class ExportFailure(val frameProcessing: Boolean, message: String) : Exception(message)

    private val isFrameProcessing: (Throwable) -> Boolean = { it is ExportFailure && it.frameProcessing }

    // ---------------------------------------------------------------------------------------------
    // Program choice
    // ---------------------------------------------------------------------------------------------

    @Test
    fun sdrFramesGetThePremultipliedProgram() {
        val source = Source()
        val program = PremultipliedMixFallback.pickProgram(
            source, useHdr = false,
            premultiplied = { Program(stock = false) },
            stock = { fail("Media3's program is not needed"); Program(stock = true) },
            onPremultipliedFailure = { fail("nothing failed") }
        )
        assertEquals(Program(stock = false), program)
        assertTrue("the overlay goes out premultiplied", source.premultipliedOutput)
        assertFalse(source.premultipliedMixFailed)
    }

    @Test
    fun aProgramThatDoesNotBuildFallsBackToMedia3sMix() {
        val source = Source()
        val linkError = IllegalStateException("glLinkProgram failed")
        val reported = mutableListOf<Exception>()
        val program = PremultipliedMixFallback.pickProgram(
            source, useHdr = false,
            premultiplied = { throw linkError },
            stock = { Program(stock = true) },
            onPremultipliedFailure = { reported += it }
        )
        assertEquals(Program(stock = true), program)
        assertFalse("Media3's mix wants straight alpha", source.premultipliedOutput)
        assertTrue(source.premultipliedMixFailed)
        assertEquals(listOf<Exception>(linkError), reported)
    }

    @Test
    fun laterClipsSkipAMixThatFailedAndHdrUsesMedia3sMix() {
        val failed = Source(premultipliedMixFailed = true)
        val next = PremultipliedMixFallback.pickProgram(
            failed, useHdr = false,
            premultiplied = { fail("a failed mix is not built again"); Program(stock = false) },
            stock = { Program(stock = true) },
            onPremultipliedFailure = { fail("nothing new failed") }
        )
        assertEquals(Program(stock = true), next)
        assertFalse(failed.premultipliedOutput)

        val hdr = Source(premultipliedOutput = true)
        val hdrProgram = PremultipliedMixFallback.pickProgram(
            hdr, useHdr = true,
            premultiplied = { fail("the premultiplied mix is SDR only"); Program(stock = false) },
            stock = { Program(stock = true) },
            onPremultipliedFailure = { fail("nothing failed") }
        )
        assertEquals(Program(stock = true), hdrProgram)
        assertFalse(hdr.premultipliedOutput)
        assertFalse("HDR is not a failure", hdr.premultipliedMixFailed)
    }

    // ---------------------------------------------------------------------------------------------
    // When to redo an export
    // ---------------------------------------------------------------------------------------------

    @Test
    fun onlyFailuresOfThePremultipliedMixRedoTheExport() {
        fun retry(source: Source, error: Throwable) =
            PremultipliedMixFallback.shouldRetryWithStockMix(source, error, isFrameProcessing)

        // The mix itself failed (configure, draw or release marked it).
        assertTrue(retry(Source(premultipliedOutput = true, premultipliedMixFailed = true), ExportFailure(true, "draw")))
        // The GPU frame chain the mix runs in failed.
        assertTrue(retry(Source(premultipliedOutput = true), ExportFailure(true, "frame chain")))
        // Encoder, muxer or decoder problems are not the mix's.
        assertFalse(retry(Source(premultipliedOutput = true), ExportFailure(false, "encoder")))
        // The failing clip already used Media3's mix (program build fell back, or HDR): nothing to switch.
        assertFalse(retry(Source(premultipliedOutput = false, premultipliedMixFailed = true), ExportFailure(true, "draw")))
        assertFalse(retry(Source(premultipliedOutput = false), ExportFailure(true, "frame chain")))
        // Cancelling is never a failure to work around.
        assertFalse(retry(Source(premultipliedOutput = true, premultipliedMixFailed = true), CancellationException("user")))
    }

    // ---------------------------------------------------------------------------------------------
    // The redo itself
    // ---------------------------------------------------------------------------------------------

    @Test
    fun aMidExportFailureRedoesTheExportOnceWithMedia3sMix() = runTest {
        val attempts = mutableListOf<Boolean>()
        val cleanUps = mutableListOf<Throwable>()
        val drawError = ExportFailure(true, "glDrawArrays: GL_INVALID_OPERATION")
        val result = PremultipliedMixFallback.runWithStockMixRetry(
            premultipliedFirst = true,
            attempt = { premultipliedMix ->
                attempts += premultipliedMix
                if (premultipliedMix) throw drawError
                "exported"
            },
            shouldRetry = { true },
            beforeRetry = { cleanUps += it }
        )
        assertEquals("exported", result)
        assertEquals(listOf(true, false), attempts)
        assertEquals(listOf<Throwable>(drawError), cleanUps)
    }

    @Test
    fun aFailedRedoReportsItsOwnErrorWithTheFirstAttached() = runTest {
        val attempts = mutableListOf<Boolean>()
        val first = ExportFailure(true, "premultiplied draw failed")
        val second = ExportFailure(true, "Media3 mix failed too")
        try {
            PremultipliedMixFallback.runWithStockMixRetry(
                premultipliedFirst = true,
                attempt = { premultipliedMix ->
                    attempts += premultipliedMix
                    throw if (premultipliedMix) first else second
                },
                shouldRetry = { true },
                beforeRetry = {}
            )
            fail("the redo failed")
        } catch (e: ExportFailure) {
            assertSame(second, e)
            assertTrue(e.suppressed.contains(first))
        }
        assertEquals("redone only once", listOf(true, false), attempts)
    }

    @Test
    fun cancellationAndUnrelatedFailuresAreNotRedone() = runTest {
        val attempts = mutableListOf<Boolean>()
        try {
            PremultipliedMixFallback.runWithStockMixRetry(
                premultipliedFirst = true,
                attempt = { attempts += it; throw CancellationException("user cancelled") },
                shouldRetry = { true },
                beforeRetry = { fail("no redo after cancelling") }
            )
            fail("cancellation goes through")
        } catch (e: CancellationException) {
            assertEquals("user cancelled", e.message)
        }
        assertEquals(listOf(true), attempts)

        attempts.clear()
        val encoder = ExportFailure(false, "encoder")
        try {
            PremultipliedMixFallback.runWithStockMixRetry(
                premultipliedFirst = true,
                attempt = { attempts += it; throw encoder },
                shouldRetry = { isFrameProcessing(it) },
                beforeRetry = { fail("not the mix's failure") }
            )
            fail("the failure goes through")
        } catch (e: ExportFailure) {
            assertSame(encoder, e)
        }
        assertEquals(listOf(true), attempts)
    }

    @Test
    fun projectsWithoutParticlesExportOnceWithMedia3sMix() = runTest {
        val attempts = mutableListOf<Boolean>()
        val error = ExportFailure(true, "frame chain")
        try {
            PremultipliedMixFallback.runWithStockMixRetry(
                premultipliedFirst = false,
                attempt = { attempts += it; throw error },
                shouldRetry = { true },
                beforeRetry = { fail("Media3's mix was already used") }
            )
            fail("the failure goes through")
        } catch (e: ExportFailure) {
            assertSame(error, e)
        }
        assertEquals(listOf(false), attempts)
    }

    /**
     * The engine's flow end to end: the first attempt builds the premultiplied program, which then fails while
     * drawing (the program marks the overlay, Media3 fails the export); the redo uses a fresh overlay with
     * Media3's mix, whose frames go out in straight alpha.
     */
    @Test
    fun exportFlowEndsOnMedia3sMixAfterADrawFailure() = runTest {
        var overlay = Source()
        val programsUsed = mutableListOf<Program>()
        val result = PremultipliedMixFallback.runWithStockMixRetry(
            premultipliedFirst = true,
            attempt = { premultipliedMix ->
                val program = if (premultipliedMix) {
                    PremultipliedMixFallback.pickProgram(
                        overlay, useHdr = false,
                        premultiplied = { Program(stock = false) },
                        stock = { Program(stock = true) },
                        onPremultipliedFailure = {}
                    )
                } else {
                    Program(stock = true) // OverlayEffect straight away
                }
                programsUsed += program
                if (!program.stock) {
                    // PremultipliedOverlayShaderProgram.drawFrame failing on this device.
                    overlay.premultipliedMixFailed = true
                    throw ExportFailure(true, "drawFrame failed")
                }
                "exported with straight alpha: ${!overlay.premultipliedOutput}"
            },
            shouldRetry = { PremultipliedMixFallback.shouldRetryWithStockMix(overlay, it, isFrameProcessing) },
            beforeRetry = { overlay = Source() }
        )
        assertEquals("exported with straight alpha: true", result)
        assertEquals(listOf(Program(stock = false), Program(stock = true)), programsUsed)
    }
}
