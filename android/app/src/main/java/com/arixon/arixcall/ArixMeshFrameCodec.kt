package com.arixon.arixcall

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Versioned, bounded framing for ARIX offline transport.
 *
 * This is framing only: it provides NO encryption, authentication, or peer identity.
 * Callers must pass ciphertext from the established ARIX session layer.
 */
internal object ArixMeshFrameCodec {
    const val KIND_DATA: Int = 1
    const val KIND_ACK: Int = 2

    const val HEADER_SIZE: Int = 36
    const val MAX_FRAGMENT_PAYLOAD: Int = 512
    const val MAX_FRAGMENTS: Int = 64
    private const val MAGIC: Int = 0x41525831 // "ARX1"
    private const val VERSION: Int = 1

    internal data class Frame(
        val kind: Int,
        val messageId: UUID,
        val sequence: Long,
        val fragmentIndex: Int,
        val fragmentCount: Int,
        val payload: ByteArray
    )

    fun encode(frame: Frame): ByteArray {
        validate(frame)
        return ByteBuffer.allocate(HEADER_SIZE + frame.payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(MAGIC)
            .put(VERSION.toByte())
            .put(frame.kind.toByte())
            .putLong(frame.messageId.mostSignificantBits)
            .putLong(frame.messageId.leastSignificantBits)
            .putLong(frame.sequence)
            .putShort(frame.fragmentIndex.toShort())
            .putShort(frame.fragmentCount.toShort())
            .putShort(frame.payload.size.toShort())
            .put(frame.payload)
            .array()
    }

    fun decode(bytes: ByteArray): Frame {
        require(bytes.size >= HEADER_SIZE) { "Frame is shorter than its header." }
        require(bytes.size <= HEADER_SIZE + MAX_FRAGMENT_PAYLOAD) { "Frame exceeds the size limit." }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require(buffer.int == MAGIC) { "Invalid ARIX frame magic." }
        require((buffer.get().toInt() and 0xff) == VERSION) { "Unsupported ARIX frame version." }

        val kind = buffer.get().toInt() and 0xff
        val messageId = UUID(buffer.long, buffer.long)
        val sequence = buffer.long
        val fragmentIndex = buffer.short.toInt() and 0xffff
        val fragmentCount = buffer.short.toInt() and 0xffff
        val payloadSize = buffer.short.toInt() and 0xffff

        require(payloadSize == buffer.remaining()) { "Frame payload length does not match its header." }
        val payload = ByteArray(payloadSize)
        buffer.get(payload)

        return Frame(kind, messageId, sequence, fragmentIndex, fragmentCount, payload).also(::validate)
    }

    private fun validate(frame: Frame) {
        require(frame.kind == KIND_DATA || frame.kind == KIND_ACK) { "Unknown frame kind." }
        require(frame.sequence >= 0L) { "Sequence must not be negative." }
        require(frame.fragmentCount in 1..MAX_FRAGMENTS) { "Invalid fragment count." }
        require(frame.fragmentIndex in 0 until frame.fragmentCount) { "Invalid fragment index." }
        require(frame.payload.size <= MAX_FRAGMENT_PAYLOAD) { "Fragment payload exceeds the size limit." }
    }
}
