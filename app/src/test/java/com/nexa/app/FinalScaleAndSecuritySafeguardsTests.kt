package com.nexa.app

import com.nexa.app.core.transfer.StreamByteCapGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scenario 32 — a peer may advertise a small file and then stream far more bytes (zip bomb / stream
 * flood). Every byte must stay inside the declared length and the 100 MB ceiling.
 */
class FinalScaleAndSecuritySafeguardsTests {

    @Test
    fun declaredSize_mustBePositiveAndWithinHardCap() {
        assertFalse(StreamByteCapGuard.validateDeclaredSize(0L).allowed)
        assertFalse(StreamByteCapGuard.validateDeclaredSize(-5L).allowed)
        assertFalse(
            "a declaration above the 100 MB gate must be rejected",
            StreamByteCapGuard.validateDeclaredSize(StreamByteCapGuard.HARD_CAP_BYTES + 1).allowed
        )
        assertTrue(StreamByteCapGuard.validateDeclaredSize(2L * 1024 * 1024).allowed)
    }

    @Test
    fun acceptChunk_allowsUpToDeclaredSizeOnly() {
        val declared = 2L * 1024 * 1024
        assertTrue(StreamByteCapGuard.acceptChunk(declared, 0L, 1).allowed)
        assertTrue(StreamByteCapGuard.acceptChunk(declared, declared - 1, 1).allowed)

        val overflow = StreamByteCapGuard.acceptChunk(declared, declared, 1)
        assertFalse("one byte past the declared length must abort the stream", overflow.allowed)
        assertEquals("DECLARED_SIZE_EXCEEDED", overflow.reason)

        val flood = StreamByteCapGuard.acceptChunk(2L * 1024 * 1024, 0L, 500L * 1024 * 1024)
        assertFalse("a 500 MB chunk for a 2 MB file must be rejected", flood.allowed)
        assertEquals("HARD_CAP_EXCEEDED", flood.reason)
    }

    @Test
    fun acceptCompletedFile_rejectsTruncatedAndOversizedStreams() {
        val declared = 1024L * 1024L
        assertTrue(StreamByteCapGuard.acceptCompletedFile(declared, declared).allowed)

        assertEquals(
            "STREAM_TRUNCATED",
            StreamByteCapGuard.acceptCompletedFile(declared, declared - 1).reason
        )
        assertEquals(
            "DECLARED_SIZE_EXCEEDED",
            StreamByteCapGuard.acceptCompletedFile(declared, declared + 1).reason
        )
        assertFalse(StreamByteCapGuard.acceptCompletedFile(0L, 0L).allowed)
    }

    @Test
    fun acceptChunk_handlesNegativeOffsetsAndEmptyChunks() {
        assertTrue(StreamByteCapGuard.acceptChunk(1024L, 10L, 0L).allowed)
        assertEquals(
            "NEGATIVE_OFFSET",
            StreamByteCapGuard.acceptChunk(1024L, -1L, 10L).reason
        )
        assertEquals(
            "ALREADY_OVER_DECLARED",
            StreamByteCapGuard.acceptChunk(1024L, 2048L, 1L).reason
        )
    }
}
