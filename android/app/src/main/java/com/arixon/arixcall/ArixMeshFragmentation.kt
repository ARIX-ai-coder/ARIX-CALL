package com.arixon.arixcall

import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Splits authenticated-session ciphertext into bounded ARIX mesh frames and safely
 * reassembles them. This layer does not encrypt, authenticate, or verify a sender.
 */
internal object ArixMeshFragmenter {
    fun fragment(
        ciphertext: ByteArray,
        sequence: Long,
        messageId: UUID = UUID.randomUUID()
    ): List<ArixMeshFrameCodec.Frame> {
        require(ciphertext.isNotEmpty()) { "Ciphertext must not be empty." }
        require(sequence >= 0L) { "Sequence must not be negative." }
        val maxBytes = ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD * ArixMeshFrameCodec.MAX_FRAGMENTS
        require(ciphertext.size <= maxBytes) { "Message exceeds the ARIX mesh size limit." }

        val count = (ciphertext.size + ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD - 1) /
            ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD
        return List(count) { index ->
            val start = index * ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD
            val end = minOf(start + ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD, ciphertext.size)
            ArixMeshFrameCodec.Frame(
                kind = ArixMeshFrameCodec.KIND_DATA,
                messageId = messageId,
                sequence = sequence,
                fragmentIndex = index,
                fragmentCount = count,
                payload = ciphertext.copyOfRange(start, end)
            )
        }
    }
}

/**
 * Bounded, out-of-order fragment collector. Call only after the surrounding
 * authenticated-session layer has verified the sender and frame integrity.
 */
internal class ArixMeshReassembler(
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    companion object {
        const val ASSEMBLY_TIMEOUT_MS = 30_000L
        const val MAX_ACTIVE_ASSEMBLIES = 32
        const val MAX_BUFFERED_BYTES = 1_048_576
        const val MAX_MESSAGE_BYTES =
            ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD * ArixMeshFrameCodec.MAX_FRAGMENTS
    }

    private data class Key(val messageId: UUID, val sequence: Long)

    private data class Assembly(
        val fragmentCount: Int,
        val parts: Array<ByteArray?>,
        var receivedCount: Int = 0,
        var totalBytes: Int = 0,
        var updatedAt: Long
    )

    private val assemblies = LinkedHashMap<Key, Assembly>()
    private var bufferedBytes = 0

    @Synchronized
    fun acceptEncoded(encodedFrame: ByteArray): ByteArray? =
        accept(ArixMeshFrameCodec.decode(encodedFrame))

    @Synchronized
    fun accept(frame: ArixMeshFrameCodec.Frame): ByteArray? {
        require(frame.kind == ArixMeshFrameCodec.KIND_DATA) { "Only data frames can be reassembled." }
        require(frame.sequence >= 0L) { "Sequence must not be negative." }
        require(frame.fragmentCount in 1..ArixMeshFrameCodec.MAX_FRAGMENTS) { "Invalid fragment count." }
        require(frame.fragmentIndex in 0 until frame.fragmentCount) { "Invalid fragment index." }
        require(frame.payload.isNotEmpty()) { "Empty data fragments are not accepted." }
        require(frame.payload.size <= ArixMeshFrameCodec.MAX_FRAGMENT_PAYLOAD) { "Fragment payload is too large." }

        val now = nowMillis()
        expireOld(now)
        val key = Key(frame.messageId, frame.sequence)
        var assembly = assemblies[key]

        if (assembly == null) {
            require(assemblies.size < MAX_ACTIVE_ASSEMBLIES) { "Too many incomplete ARIX messages." }
            assembly = Assembly(frame.fragmentCount, arrayOfNulls(frame.fragmentCount), updatedAt = now)
            assemblies[key] = assembly
        } else if (assembly.fragmentCount != frame.fragmentCount) {
            discard(key, assembly)
            throw IllegalArgumentException("Fragment metadata changed during reassembly.")
        }
        val current = assembly ?: throw IllegalStateException("Could not create fragment assembly.")

        val existing = current.parts[frame.fragmentIndex]
        if (existing != null) {
            if (!existing.contentEquals(frame.payload)) {
                discard(key, assembly)
                throw IllegalArgumentException("Conflicting duplicate fragment.")
            }
            current.updatedAt = now
            return null
        }

        require(current.totalBytes + frame.payload.size <= MAX_MESSAGE_BYTES) {
            discard(key, current)
            "Reassembled message exceeds the size limit."
        }
        require(bufferedBytes + frame.payload.size <= MAX_BUFFERED_BYTES) {
            discard(key, current)
            "ARIX reassembly memory limit reached."
        }

        current.parts[frame.fragmentIndex] = frame.payload.copyOf()
        current.receivedCount += 1
        current.totalBytes += frame.payload.size
        current.updatedAt = now
        bufferedBytes += frame.payload.size

        if (current.receivedCount != current.fragmentCount) return null

        val output = ByteArrayOutputStream(current.totalBytes)
        current.parts.forEach { part ->
            val bytes = part ?: throw IllegalStateException("Missing fragment in completed message.")
            output.write(bytes)
        }
        discard(key, current)
        return output.toByteArray()
    }

    @Synchronized
    fun clear() {
        assemblies.clear()
        bufferedBytes = 0
    }

    @Synchronized
    fun activeAssemblyCount(): Int = assemblies.size

    @Synchronized
    fun bufferedByteCount(): Int = bufferedBytes

    private fun expireOld(now: Long) {
        val expired = assemblies.entries
            .filter { now - it.value.updatedAt >= ASSEMBLY_TIMEOUT_MS }
            .map { it.key to it.value }
        expired.forEach { (key, value) -> discard(key, value) }
    }

    private fun discard(key: Key, assembly: Assembly) {
        if (assemblies.remove(key) != null) {
            bufferedBytes = (bufferedBytes - assembly.totalBytes).coerceAtLeast(0)
        }
    }
}
