package com.arixon.arixcall

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class ArixMeshReliableChannelTest {
    // Test-only authenticated envelope. Production must supply a real per-peer
    // authenticated session; this fixed fixture key is never used by the app.
    private val testKey = ByteArray(32) { (it + 11).toByte() }

    private fun tag(bytes: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(testKey, "HmacSHA256"))
        return mac.doFinal(bytes)
    }

    private fun seal(bytes: ByteArray): ByteArray = tag(bytes) + bytes

    private fun open(packet: ByteArray): ByteArray? {
        if (packet.size <= 32) return null
        val suppliedTag = packet.copyOfRange(0, 32)
        val payload = packet.copyOfRange(32, packet.size)
        return if (MessageDigest.isEqual(suppliedTag, tag(payload))) payload else null
    }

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
    fun rejectsTamperedAuthenticatedPacket() {
        var delivered = false
        val channel = ArixMeshReliableChannel(::seal, ::open, { true }, { _, _ -> delivered = true })
        val frame = ArixMeshFragmenter.fragment(byteArrayOf(7, 8, 9), 5L).single()
        val packet = seal(ArixMeshFrameCodec.encode(frame))
        packet[packet.lastIndex] = (packet.last().toInt() xor 0x01).toByte()

        assertFalse(channel.receivePacket(packet))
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
