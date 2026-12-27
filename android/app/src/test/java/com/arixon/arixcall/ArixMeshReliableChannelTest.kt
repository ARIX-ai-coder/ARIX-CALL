package com.arixon.arixcall

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArixMeshReliableChannelTest {
    private fun seal(bytes: ByteArray): ByteArray = byteArrayOf(0x55) + bytes
    private fun open(bytes: ByteArray): ByteArray? =
        if (bytes.isNotEmpty() && bytes[0] == 0x55.toByte()) bytes.copyOfRange(1, bytes.size) else null

    @Test
    fun sendsFragmentsReceivesCiphertextAndCompletesAuthenticatedAcks() {
        val aToB = mutableListOf<ByteArray>()
        val bToA = mutableListOf<ByteArray>()
        var delivered: ByteArray? = null
        val sender = ArixMeshReliableChannel(::seal, ::open, { aToB.add(it); true }, { _, _ -> })
        val receiver = ArixMeshReliableChannel(::seal, ::open, { bToA.add(it); true }, { _, bytes -> delivered = bytes })
        val ciphertext = ByteArray(900) { (it % 251).toByte() }

        assertTrue(sender.sendCiphertext(21L, ciphertext))
        assertEquals(2, aToB.size)
        aToB.forEach { assertTrue(receiver.receivePacket(it)) }
        assertArrayEquals(ciphertext, delivered)
        assertEquals(2, bToA.size)
        bToA.forEach { assertTrue(sender.receivePacket(it)) }
        assertEquals(0, sender.pendingMessageCount())
    }

    @Test
    fun rejectsUnprotectedPacketsAndDoesNotDeliverThem() {
        var delivered = false
        val channel = ArixMeshReliableChannel(::seal, ::open, { true }, { _, _ -> delivered = true })
        val frame = ArixMeshFragmenter.fragment(byteArrayOf(1, 2, 3), 1L).single()
        assertFalse(channel.receivePacket(ArixMeshFrameCodec.encode(frame)))
        assertFalse(delivered)
    }

    @Test
    fun duplicateCompletedMessageIsNotDeliveredTwice() {
        var deliveries = 0
        val channel = ArixMeshReliableChannel(
            ::seal, ::open, { true },
            { _, _ -> deliveries += 1 }
        )
        val frame = ArixMeshFragmenter.fragment(byteArrayOf(4, 5, 6), 44L).single()
        val packet = seal(ArixMeshFrameCodec.encode(frame))
        assertTrue(channel.receivePacket(packet))
        assertFalse(channel.receivePacket(packet))
        assertEquals(1, deliveries)
    }

    @Test
    fun resetClearsPeerSessionReplayState() {
        var deliveries = 0
        val channel = ArixMeshReliableChannel(
            ::seal, ::open, { true },
            { _, _ -> deliveries += 1 }
        )
        val frame = ArixMeshFragmenter.fragment(byteArrayOf(9), 2L).single()
        val packet = seal(ArixMeshFrameCodec.encode(frame))
        assertTrue(channel.receivePacket(packet))
        channel.reset()
        assertTrue(channel.receivePacket(packet))
        assertEquals(2, deliveries)
    }
}
