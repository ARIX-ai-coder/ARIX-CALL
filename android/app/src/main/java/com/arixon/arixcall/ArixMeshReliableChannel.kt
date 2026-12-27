package com.arixon.arixcall

/**
 * Packet-level reliable message coordinator for ARIX offline links.
 *
 * The supplied sealFrame/openFrame functions MUST provide authenticated protection
 * for the complete encoded frame (including ACKs). openFrame must return null for
 * unauthenticated or malformed protected packets. Do not use identity/no-op functions
 * in production. The ciphertext passed to sendCiphertext must already come from the
 * authenticated ARIX end-to-end session.
 *
 * sendPacket and receivePacket operate on complete protected packets. A byte-stream
 * transport such as BLE GATT must add its own bounded packet chunking/reassembly
 * before calling this class.
 */
internal class ArixMeshReliableChannel(
    private val sealFrame: (ByteArray) -> ByteArray?,
    private val openFrame: (ByteArray) -> ByteArray?,
    private val sendPacket: (ByteArray) -> Boolean,
    private val onCiphertextReceived: (Long, ByteArray) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
    private val reliability = ArixMeshReliability()
    private val reassembler = ArixMeshReassembler()
    private val replayWindow = ArixMeshReplayWindow()

    /** Registers a message before sending, so fast ACKs cannot race registration. */
    @Synchronized
    fun sendCiphertext(sequence: Long, ciphertext: ByteArray): Boolean {
        val frames = try {
            ArixMeshFragmenter.fragment(ciphertext, sequence)
        } catch (error: IllegalArgumentException) {
            onStatus(error.message ?: "Invalid offline message.")
            return false
        }
        if (!reliability.register(frames)) {
            onStatus("Offline delivery queue is full or message sequence is already pending.")
            return false
        }
        var allSent = true
        frames.forEach { frame ->
            if (!sendEncodedFrame(frame)) allSent = false
        }
        return allSent
    }

    /**
     * Accepts one complete protected packet. ACK processing occurs only after
     * openFrame has authenticated it. DATA replay checks happen after full reassembly
     * because all fragments of one message share the same sequence number.
     */
    @Synchronized
    fun receivePacket(protectedPacket: ByteArray): Boolean {
        val encoded = try {
            openFrame(protectedPacket) ?: return false
        } catch (_: Exception) {
            return false
        }
        val frame = try {
            ArixMeshFrameCodec.decode(encoded)
        } catch (_: IllegalArgumentException) {
            return false
        }

        if (frame.kind == ArixMeshFrameCodec.KIND_ACK) {
            return try {
                reliability.acknowledge(frame)
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        // ACK each authenticated fragment, including duplicates, so lost ACKs recover.
        if (!sendEncodedFrame(frame.toAckFrame())) {
            onStatus("Authenticated fragment received, but its ACK could not be sent.")
        }

        val completed = try {
            reassembler.accept(frame)
        } catch (error: IllegalArgumentException) {
            onStatus(error.message ?: "Invalid offline fragment.")
            return false
        } ?: return true

        if (!replayWindow.acceptAuthenticated(frame.sequence)) {
            onStatus("Duplicate or expired offline message rejected.")
            return false
        }
        onCiphertextReceived(frame.sequence, completed)
        return true
    }

    /** Call periodically; returned frames are only unacknowledged fragments. */
    @Synchronized
    fun retryDue(): Int {
        val due = reliability.dueRetries()
        var sent = 0
        due.forEach { if (sendEncodedFrame(it)) sent += 1 }
        return sent
    }

    @Synchronized
    fun pendingMessageCount(): Int = reliability.pendingMessageCount()

    /** Reset all per-peer transport state when its authenticated session ends. */
    @Synchronized
    fun reset() {
        reliability.clear()
        reassembler.clear()
        replayWindow.reset()
    }

    private fun sendEncodedFrame(frame: ArixMeshFrameCodec.Frame): Boolean {
        val protected = try {
            sealFrame(ArixMeshFrameCodec.encode(frame))
        } catch (_: Exception) {
            null
        } ?: return false
        return try {
            sendPacket(protected)
        } catch (_: Exception) {
            false
        }
    }
}
