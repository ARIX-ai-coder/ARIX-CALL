package com.arixon.arixcall

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArixMeshReliabilityTest {
    @Test
    fun retriesOnlyUnacknowledgedFragmentsAndStopsAfterLimit() {
        var now = 0L
        val reliability = ArixMeshReliability({ now }, ackTimeoutMs = 100L, maxAttempts = 3)
        val frames = ArixMeshFragmenter.fragment(ByteArray(1_100) { it.toByte() }, 7L)
        assertTrue(reliability.register(frames))
        assertEquals(1, reliability.pendingMessageCount())

        assertTrue(reliability.acknowledge(frames[0].toAckFrame()))
        now = 100L
        assertEquals(listOf(1, 2), reliability.dueRetries().map { it.fragmentIndex })

        now = 200L
        assertEquals(listOf(1, 2), reliability.dueRetries().map { it.fragmentIndex })
        now = 300L
        assertTrue(reliability.dueRetries().isEmpty())
        assertEquals(0, reliability.pendingMessageCount())
    }

    @Test
    fun removesMessageAfterAllFragmentsAreAcknowledged() {
        val reliability = ArixMeshReliability()
        val frames = ArixMeshFragmenter.fragment(ByteArray(700), 8L)
        assertTrue(reliability.register(frames))
        frames.forEach { assertTrue(reliability.acknowledge(it.toAckFrame())) }
        assertEquals(0, reliability.pendingMessageCount())
    }

    @Test
    fun rejectsInvalidOrUnmatchedAckWithoutChangingPendingState() {
        val reliability = ArixMeshReliability()
        val frames = ArixMeshFragmenter.fragment(ByteArray(700), 9L)
        assertTrue(reliability.register(frames))
        val wrongId = frames[0].toAckFrame().copy(messageId = UUID.randomUUID())
        assertFalse(reliability.acknowledge(wrongId))
        assertEquals(1, reliability.pendingMessageCount())
    }

    @Test
    fun boundsPendingQueue() {
        val reliability = ArixMeshReliability(maxPendingMessages = 1)
        val first = ArixMeshFragmenter.fragment(byteArrayOf(1), 1L)
        val second = ArixMeshFragmenter.fragment(byteArrayOf(2), 2L)
        assertTrue(reliability.register(first))
        assertFalse(reliability.register(second))
    }

    @Test
    fun replayWindowAcceptsOutOfOrderOnceAndRejectsDuplicatesAndOldValues() {
        val window = ArixMeshReplayWindow(windowSize = 4)
        assertTrue(window.acceptAuthenticated(10L))
        assertTrue(window.acceptAuthenticated(12L))
        assertTrue(window.acceptAuthenticated(11L))
        assertFalse(window.acceptAuthenticated(11L))
        assertFalse(window.acceptAuthenticated(8L))
        assertTrue(window.acceptAuthenticated(13L))
        assertTrue(window.acceptAuthenticated(14L))
        assertFalse(window.acceptAuthenticated(10L))
    }

    @Test
    fun replayWindowRejectsNegativeAndCanResetForNewSession() {
        val window = ArixMeshReplayWindow()
        assertFalse(window.acceptAuthenticated(-1L))
        assertTrue(window.acceptAuthenticated(50L))
        window.reset()
        assertTrue(window.acceptAuthenticated(1L))
    }
}
