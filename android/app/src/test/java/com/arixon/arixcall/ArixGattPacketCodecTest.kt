package com.arixon.arixcall

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ArixGattPacketCodecTest {
    @Test fun roundTripAcrossSmallGattValues() {
        val packet = ByteArray(1_337) { (it % 251).toByte() }
        val chunks = ArixGattPacketCodec.fragment(packet, 20 + ArixGattPacketCodec.HEADER_BYTES)
        val reassembler = ArixGattPacketReassembler()
        var result: ByteArray? = null
        chunks.reversed().forEach { result = reassembler.accept(it) ?: result }
        assertArrayEquals(packet, result)
    }

    @Test fun identicalDuplicateChunkIsIgnored() {
        val chunks = ArixGattPacketCodec.fragment(ByteArray(100) { it.toByte() }, 48)
        val reassembler = ArixGattPacketReassembler()
        assertNull(reassembler.accept(chunks[0]))
        assertNull(reassembler.accept(chunks[0]))
    }

    @Test fun rejectsBadMagicAndTruncatedChunk() {
        val valid = ArixGattPacketCodec.fragment(byteArrayOf(1, 2, 3), 64).single()
        val bad = valid.copyOf().also { it[0] = 0 }
        try { ArixGattPacketCodec.decode(bad); fail("bad magic accepted") }
        catch (_: IllegalArgumentException) {}
        try { ArixGattPacketCodec.decode(ByteArray(ArixGattPacketCodec.HEADER_BYTES)); fail("truncated accepted") }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun conflictingDuplicateDiscardsAssembly() {
        val chunks = ArixGattPacketCodec.fragment(ByteArray(90) { it.toByte() }, 48)
        val reassembler = ArixGattPacketReassembler()
        assertNull(reassembler.accept(chunks[0]))
        val changed = chunks[0].copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        try { reassembler.accept(changed); fail("conflicting duplicate accepted") }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun rejectsTooSmallGattValue() {
        try {
            ArixGattPacketCodec.fragment(byteArrayOf(1), ArixGattPacketCodec.HEADER_BYTES)
            fail("small value accepted")
        } catch (_: IllegalArgumentException) {}
    }
}
