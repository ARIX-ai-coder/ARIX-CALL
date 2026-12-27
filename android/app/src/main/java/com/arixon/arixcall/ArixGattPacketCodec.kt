package com.arixon.arixcall

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Adds packet boundaries to BLE GATT writes/notifications.
 * Transport framing only: packets must already be authenticated ciphertext.
 *
 * The 16-byte header fits inside the default 20-byte ATT value (MTU 23),
 * leaving 4 payload bytes on older/limited BLE devices. A 48-bit packet token
 * is used only for reassembly correlation; it is not an identity or security key.
 */
internal object ArixGattPacketCodec {
    private const val MAGIC = 0x4152 // AR
    const val HEADER_BYTES = 16
    const val MAX_PACKET_BYTES = 32_768
    const val MAX_CHUNKS = 8_192

    data class Chunk(
        val packetId: UUID,
        val index: Int,
        val count: Int,
        val totalBytes: Int,
        val payload: ByteArray
    )

    fun fragment(packet: ByteArray, maxGattValueBytes: Int, packetId: UUID = UUID.randomUUID()): List<ByteArray> {
        require(packet.isNotEmpty() && packet.size <= MAX_PACKET_BYTES) { "Invalid GATT packet size." }
        require(maxGattValueBytes > HEADER_BYTES) { "BLE GATT value is too small for ARIX framing." }
        val payloadLimit = maxGattValueBytes - HEADER_BYTES
        val count = (packet.size + payloadLimit - 1) / payloadLimit
        require(count <= MAX_CHUNKS) { "Too many GATT chunks." }
        val token = packetId.leastSignificantBits and 0x0000FFFFFFFFFFFFL
        return List(count) { index ->
            val start = index * payloadLimit
            val end = minOf(start + payloadLimit, packet.size)
            val payload = packet.copyOfRange(start, end)
            val buffer = ByteBuffer.allocate(HEADER_BYTES + payload.size).order(ByteOrder.BIG_ENDIAN)
            buffer.putShort(MAGIC.toShort())
            for (shift in 40 downTo 0 step 8) buffer.put((token ushr shift).toByte())
            buffer.putShort(index.toShort())
            buffer.putShort(count.toShort())
            buffer.putInt(packet.size)
            buffer.put(payload)
            buffer.array()
        }
    }

    fun decode(bytes: ByteArray): Chunk {
        require(bytes.size > HEADER_BYTES) { "Truncated GATT chunk." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require((buffer.short.toInt() and 0xffff) == MAGIC) { "Invalid ARIX GATT chunk magic." }
        var token = 0L
        repeat(6) { token = (token shl 8) or (buffer.get().toLong() and 0xffL) }
        val index = buffer.short.toInt() and 0xffff
        val count = buffer.short.toInt() and 0xffff
        val total = buffer.int
        require(count in 1..MAX_CHUNKS && index < count) { "Invalid GATT chunk index/count." }
        require(total in 1..MAX_PACKET_BYTES) { "Invalid GATT packet length." }
        val payload = ByteArray(buffer.remaining())
        buffer.get(payload)
        require(payload.isNotEmpty() && payload.size <= total) { "Invalid GATT chunk payload." }
        return Chunk(UUID(0L, token), index, count, total, payload)
    }
}

/** Bounded packet reassembly for one authenticated peer/connection. */
internal class ArixGattPacketReassembler(
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    companion object {
        const val MAX_ACTIVE_PACKETS = 8
        const val MAX_BUFFERED_BYTES = 65_536
        const val PACKET_TIMEOUT_MS = 15_000L
    }

    private data class Assembly(
        val count: Int,
        val total: Int,
        val parts: Array<ByteArray?>,
        var received: Int = 0,
        var bytes: Int = 0,
        var updatedAt: Long
    )

    private val active = LinkedHashMap<UUID, Assembly>()
    private var buffered = 0

    @Synchronized
    fun accept(encodedChunk: ByteArray): ByteArray? {
        val chunk = ArixGattPacketCodec.decode(encodedChunk)
        val now = nowMillis()
        expire(now)
        var assembly = active[chunk.packetId]
        if (assembly == null) {
            require(active.size < MAX_ACTIVE_PACKETS) { "Too many incomplete GATT packets." }
            assembly = Assembly(chunk.count, chunk.totalBytes, arrayOfNulls(chunk.count), updatedAt = now)
            active[chunk.packetId] = assembly
        } else if (assembly.count != chunk.count || assembly.total != chunk.totalBytes) {
            discard(chunk.packetId, assembly)
            throw IllegalArgumentException("GATT chunk metadata changed.")
        }
        val current = assembly
        val previous = current.parts[chunk.index]
        if (previous != null) {
            require(previous.contentEquals(chunk.payload)) { "Conflicting duplicate GATT chunk." }
            current.updatedAt = now
            return null
        }
        require(current.bytes + chunk.payload.size <= current.total) {
            discard(chunk.packetId, current)
            "GATT chunks exceed declared packet length."
        }
        require(buffered + chunk.payload.size <= MAX_BUFFERED_BYTES) {
            discard(chunk.packetId, current)
            "GATT reassembly memory limit reached."
        }
        current.parts[chunk.index] = chunk.payload.copyOf()
        current.received += 1
        current.bytes += chunk.payload.size
        current.updatedAt = now
        buffered += chunk.payload.size
        if (current.received != current.count) return null
        require(current.bytes == current.total) {
            discard(chunk.packetId, current)
            "Completed GATT packet length does not match declaration."
        }
        val output = ByteArrayOutputStream(current.total)
        current.parts.forEach { part -> output.write(part ?: error("Missing GATT chunk.")) }
        discard(chunk.packetId, current)
        return output.toByteArray()
    }

    @Synchronized
    fun clear() {
        active.clear()
        buffered = 0
    }

    private fun expire(now: Long) {
        active.entries.filter { now - it.value.updatedAt >= PACKET_TIMEOUT_MS }
            .map { it.key to it.value }.forEach { (id, assembly) -> discard(id, assembly) }
    }

    private fun discard(id: UUID, assembly: Assembly) {
        if (active.remove(id) != null) buffered = (buffered - assembly.bytes).coerceAtLeast(0)
    }
}
