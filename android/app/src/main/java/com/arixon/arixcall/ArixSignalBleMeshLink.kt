package com.arixon.arixcall

import android.content.Context
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end offline BLE mesh link for one already-verified ARIX contact.
 *
 * The caller must establish and verify the Signal session before constructing this
 * class. sendProtectedPacket must carry opaque Signal ciphertext over the connected
 * GATT client/server. Incoming GATT chunks are reassembled here before authenticated
 * Signal-frame processing. No plaintext transport fallback exists.
 *
 * This class does not perform contact approval or identity pinning; those are hard
 * prerequisites owned by the account/contact and Signal session layers.
 */
internal class ArixSignalBleMeshLink(
    context: Context,
    localUid: String,
    peerUid: String,
    private val sendProtectedPacket: (ByteArray) -> Boolean,
    private val onTextMessage: (Long, String) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
    private val packetReassembler = ArixGattPacketReassembler()
    private val nextSequence = AtomicLong(System.currentTimeMillis().coerceAtLeast(1L))

    private val channel = ArixSignalMeshChannelFactory.create(
        context = context,
        localUid = localUid,
        peerUid = peerUid,
        sendPacket = sendProtectedPacket,
        onCiphertextReceived = { sequence, plaintext ->
            val text = try {
                StandardCharsets.UTF_8.newDecoder().decode(
                    java.nio.ByteBuffer.wrap(plaintext)
                ).toString()
            } catch (_: Exception) {
                onStatus("Authenticated mesh payload was not valid UTF-8 text.")
                return@create
            }
            onTextMessage(sequence, text)
        },
        onStatus = onStatus
    )

    /** Encrypts and sends one text message; plaintext is never passed to GATT. */
    @Synchronized
    fun sendText(message: String): Boolean {
        val body = message.trim()
        if (body.isEmpty()) return false
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > 32_768) {
            onStatus("Offline message is too large (maximum 32 KiB).")
            return false
        }
        return channel.sendCiphertext(nextSequence.getAndIncrement(), bytes)
    }

    /**
     * Accepts one raw GATT characteristic value (a chunk from ArixGattPacketCodec).
     * Returns true only when a complete protected packet was accepted by the
     * authenticated Signal mesh channel.
     */
    @Synchronized
    fun receiveGattChunk(chunk: ByteArray): Boolean {
        val protectedPacket = try {
            packetReassembler.accept(chunk)
        } catch (error: IllegalArgumentException) {
            onStatus("Rejected malformed BLE packet: ${error.message ?: "invalid chunk"}")
            return false
        } ?: return true
        return channel.receivePacket(protectedPacket)
    }

    /** Caller should invoke on a short periodic schedule while the link is active. */
    @Synchronized
    fun retryDue(): Int = channel.retryDue()

    @Synchronized
    fun pendingMessageCount(): Int = channel.pendingMessageCount()

    /** Clears partial packets and reliability state when this peer disconnects. */
    @Synchronized
    fun close() {
        packetReassembler.clear()
        channel.reset()
    }
}
