package com.arixon.arixcall

import java.util.UUID

/**
 * Bounded per-fragment delivery tracking for the offline mesh.
 *
 * IMPORTANT: ACK frames are not authenticated by this class. The caller MUST
 * verify the enclosing ARIX session/MAC before calling acknowledge(). Likewise,
 * received DATA must pass authenticated-session verification before replay checks.
 * This class is transport reliability state, not cryptography or peer identity.
 */
internal class ArixMeshReliability(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ackTimeoutMs: Long = DEFAULT_ACK_TIMEOUT_MS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val maxPendingMessages: Int = DEFAULT_MAX_PENDING_MESSAGES
) {
    companion object {
        const val DEFAULT_ACK_TIMEOUT_MS = 1_500L
        const val DEFAULT_MAX_ATTEMPTS = 4
        const val DEFAULT_MAX_PENDING_MESSAGES = 64
    }

    private data class MessageKey(val messageId: UUID, val sequence: Long)
    private data class Pending(
        val frames: List<ArixMeshFrameCodec.Frame>,
        val acknowledged: BooleanArray,
        var attempts: Int,
        var lastSentAt: Long
    )

    private val pending = LinkedHashMap<MessageKey, Pending>()

    init {
        require(ackTimeoutMs > 0L)
        require(maxAttempts >= 1)
        require(maxPendingMessages >= 1)
    }

    /** Register before sending the original DATA frames. Returns false when bounded queue is full. */
    @Synchronized
    fun register(frames: List<ArixMeshFrameCodec.Frame>): Boolean {
        require(frames.isNotEmpty())
        val first = frames.first()
        require(first.kind == ArixMeshFrameCodec.KIND_DATA)
        require(first.sequence >= 0L)
        require(frames.size == first.fragmentCount)
        require(frames.all {
            it.kind == ArixMeshFrameCodec.KIND_DATA &&
                it.messageId == first.messageId &&
                it.sequence == first.sequence &&
                it.fragmentCount == first.fragmentCount &&
                it.fragmentIndex in frames.indices
        }) { "Frames must be one complete, consistently indexed message." }
        val key = MessageKey(first.messageId, first.sequence)
        if (pending.containsKey(key)) return false
        if (pending.size >= maxPendingMessages) return false
        pending[key] = Pending(
            frames = frames.sortedBy { it.fragmentIndex },
            acknowledged = BooleanArray(frames.size),
            attempts = 1,
            lastSentAt = nowMillis()
        )
        return true
    }

    /**
     * Call only after the ACK's authenticated session tag/signature has been verified.
     * ACKs acknowledge one fragment; duplicate ACKs are harmless.
     */
    @Synchronized
    fun acknowledge(ack: ArixMeshFrameCodec.Frame): Boolean {
        require(ack.kind == ArixMeshFrameCodec.KIND_ACK)
        require(ack.payload.isEmpty()) { "ACK frames must not contain a payload." }
        val key = MessageKey(ack.messageId, ack.sequence)
        val message = pending[key] ?: return false
        if (ack.fragmentCount != message.frames.size ||
            ack.fragmentIndex !in message.acknowledged.indices
        ) return false
        message.acknowledged[ack.fragmentIndex] = true
        if (message.acknowledged.all { it }) pending.remove(key)
        return true
    }

    /** Returns only due, unacknowledged frames. Each returned frame consumes one retry attempt. */
    @Synchronized
    fun dueRetries(): List<ArixMeshFrameCodec.Frame> {
        val now = nowMillis()
        val retry = ArrayList<ArixMeshFrameCodec.Frame>()
        val exhausted = ArrayList<MessageKey>()
        pending.forEach { (key, message) ->
            if (now - message.lastSentAt < ackTimeoutMs) return@forEach
            if (message.attempts >= maxAttempts) {
                exhausted.add(key)
            } else {
                message.frames.forEachIndexed { index, frame ->
                    if (!message.acknowledged[index]) retry.add(frame)
                }
                message.attempts += 1
                message.lastSentAt = now
            }
        }
        exhausted.forEach(pending::remove)
        return retry
    }

    @Synchronized
    fun pendingMessageCount(): Int = pending.size

    @Synchronized
    fun clear() = pending.clear()

    companion object Defaults {
        const val DEFAULT_ACK_TIMEOUT_MS = 1_500L
        const val DEFAULT_MAX_ATTEMPTS = 4
        const val DEFAULT_MAX_PENDING_MESSAGES = 64
    }
}

/** Creates a per-fragment ACK envelope; authenticate it in the active session before transmission. */
internal fun ArixMeshFrameCodec.Frame.toAckFrame(): ArixMeshFrameCodec.Frame {
    require(kind == ArixMeshFrameCodec.KIND_DATA)
    return copy(kind = ArixMeshFrameCodec.KIND_ACK, payload = byteArrayOf())
}

/**
 * Sliding replay window for monotonically increasing per-session message sequences.
 * Call acceptAuthenticated() ONLY after cryptographic session authentication succeeds.
 */
internal class ArixMeshReplayWindow(private val windowSize: Int = DEFAULT_WINDOW_SIZE) {
    companion object {
        const val DEFAULT_WINDOW_SIZE = 64
    }

    private var highestSequence = -1L
    private var seenBits = 0L

    init {
        require(windowSize in 1..64)
    }

    @Synchronized
    fun acceptAuthenticated(sequence: Long): Boolean {
        if (sequence < 0L) return false
        if (highestSequence == -1L) {
            highestSequence = sequence
            seenBits = 1L
            return true
        }
        if (sequence > highestSequence) {
            val shift = sequence - highestSequence
            seenBits = if (shift >= windowSize) 1L else (seenBits shl shift.toInt()) or 1L
            highestSequence = sequence
            return true
        }
        val distance = highestSequence - sequence
        if (distance >= windowSize) return false
        val mask = 1L shl distance.toInt()
        if ((seenBits and mask) != 0L) return false
        seenBits = seenBits or mask
        return true
    }

    @Synchronized
    fun reset() {
        highestSequence = -1L
        seenBits = 0L
    }
}
