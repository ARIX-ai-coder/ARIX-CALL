package com.arixon.arixcall

import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ArixMeshFragmentationTest {
    @Test
    fun fragmentsAndReassemblesOutOfOrder() {
        val input = ByteArray(1_700) { (it % 251).toByte() }
        val frames = ArixMeshFragmenter.fragment(input, 12L, UUID.fromString("123e4567-e89b-12d3-a456-426614174000"))
        val reassembler = ArixMeshReassembler()

        assertEquals(4, frames.size)
        assertNull(reassembler.accept(frames[2]))
        assertNull(reassembler.accept(frames[0]))
        assertNull(reassembler.accept(frames[3]))
        assertArrayEquals(input, reassembler.accept(frames[1]))
        assertEquals(0, reassembler.activeAssemblyCount())
        assertEquals(0, reassembler.bufferedByteCount())
    }

    @Test
    fun acceptsIdenticalDuplicateWithoutDoubleCounting() {
        val input = ByteArray(1_200) { it.toByte() }
        val frames = ArixMeshFragmenter.fragment(input, 4L)
        val reassembler = ArixMeshReassembler()

        assertNull(reassembler.accept(frames[0]))
        assertNull(reassembler.accept(frames[0]))
        assertEquals(frames[0].payload.size, reassembler.bufferedByteCount())
        assertNull(reassembler.accept(frames[1]))
        assertArrayEquals(input, reassembler.accept(frames[2]))
    }

    @Test
    fun rejectsConflictingDuplicateAndDiscardsAssembly() {
        val frames = ArixMeshFragmenter.fragment(ByteArray(700) { it.toByte() }, 5L)
        val reassembler = ArixMeshReassembler()
        reassembler.accept(frames[0])
        val conflict = frames[0].copy(payload = byteArrayOf(99))

        assertThrows(IllegalArgumentException::class.java) { reassembler.accept(conflict) }
        assertEquals(0, reassembler.activeAssemblyCount())
        assertEquals(0, reassembler.bufferedByteCount())
    }

    @Test
    fun rejectsOversizedMessageBeforeFragmenting() {
        val tooLarge = ByteArray(
            ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD * ArixMeshFrameCodec.MAX_FRAGMENTS + 1
        )
        assertThrows(IllegalArgumentException::class.java) {
            ArixMeshFragmenter.fragment(tooLarge, 1L)
        }
    }

    @Test
    fun expiresIncompleteAssemblies() {
        var now = 100L
        val frames = ArixMeshFragmenter.fragment(ByteArray(700) { it.toByte() }, 6L)
        val reassembler = ArixMeshReassembler { now }

        reassembler.accept(frames[0])
        assertEquals(1, reassembler.activeAssemblyCount())
        now += ArixMeshReassembler.ASSEMBLY_TIMEOUT_MS
        assertNull(reassembler.accept(frames[1]))
        assertEquals(1, reassembler.activeAssemblyCount())
        assertEquals(frames[1].payload.size, reassembler.bufferedByteCount())
    }
}
