package com.arixon.arixcall

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ArixMeshFrameCodecTest {
    @Test
    fun roundTripsDataFrame() {
        val payload = byteArrayOf(0, 1, 2, 3, 0xff.toByte())
        val frame = ArixMeshFrameCodec.Frame(
            kind = ArixMeshFrameCodec.KIND_DATA,
            messageId = UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
            sequence = 42L,
            fragmentIndex = 1,
            fragmentCount = 3,
            payload = payload
        )

        val decoded = ArixMeshFrameCodec.decode(ArixMeshFrameCodec.encode(frame))

        assertEquals(frame.kind, decoded.kind)
        assertEquals(frame.messageId, decoded.messageId)
        assertEquals(frame.sequence, decoded.sequence)
        assertEquals(frame.fragmentIndex, decoded.fragmentIndex)
        assertEquals(frame.fragmentCount, decoded.fragmentCount)
        assertArrayEquals(frame.payload, decoded.payload)
    }

    @Test
    fun rejectsTruncatedFrame() {
        assertThrows(IllegalArgumentException::class.java) {
            ArixMeshFrameCodec.decode(byteArrayOf(1, 2, 3))
        }
    }

    @Test
    fun rejectsInvalidMagic() {
        val frame = ArixMeshFrameCodec.Frame(
            ArixMeshFrameCodec.KIND_DATA, UUID.randomUUID(), 1L, 0, 1, byteArrayOf(7)
        )
        val encoded = ArixMeshFrameCodec.encode(frame)
        ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN).putInt(0)

        assertThrows(IllegalArgumentException::class.java) {
            ArixMeshFrameCodec.decode(encoded)
        }
    }

    @Test
    fun rejectsOversizedPayload() {
        val frame = ArixMeshFrameCodec.Frame(
            ArixMeshFrameCodec.KIND_DATA,
            UUID.randomUUID(),
            1L,
            0,
            1,
            ByteArray(ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD + 1)
        )
        assertThrows(IllegalArgumentException::class.java) {
            ArixMeshFrameCodec.encode(frame)
        }
    }

    @Test
    fun rejectsInvalidFragmentIndex() {
        val frame = ArixMeshFrameCodec.Frame(
            ArixMeshFrameCodec.KIND_DATA, UUID.randomUUID(), 1L, 2, 2, byteArrayOf()
        )
        assertThrows(IllegalArgumentException::class.java) {
            ArixMeshFrameCodec.encode(frame)
        }
    }
}
