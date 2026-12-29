package com.arixon.arixcall

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Lifecycle adapter joining an authenticated Signal BLE mesh link to a GATT
 * packet transport. The transport callback must send opaque packet bytes only.
 *
 * Construction fails closed if the peer has no verified Signal session. Call
 * receiveGattChunk for each GATT characteristic value and sendText for outgoing
 * plaintext; plaintext is encrypted inside ArixSignalBleMeshLink before transport.
 * The periodic retry pump is stopped and channel state cleared on close.
 */
internal class ArixSignalBleGattBridge(
    context: Context,
    localUid: String,
    peerUid: String,
    private val sendProtectedPacket: (ByteArray) -> Boolean,
    private val onTextMessage: (Long, String) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
    companion object {
        private const val RETRY_INTERVAL_MS = 1_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private val link = ArixSignalBleMeshLink(
        context = context.applicationContext,
        localUid = localUid,
        peerUid = peerUid,
        sendProtectedPacket = { packet ->
            if (closed) false else sendProtectedPacket(packet)
        },
        onTextMessage = { sequence, message ->
            // GATT callbacks may arrive on a Binder thread; Compose state must be
            // touched only from the main thread.
            handler.post { if (!closed) onTextMessage(sequence, message) }
        },
        onStatus = ::dispatchStatus
    )

    private val retryPump = object : Runnable {
        override fun run() {
            if (closed) return
            try {
                link.retryDue()
            } catch (error: Exception) {
                dispatchStatus("BLE encrypted-message retry stopped: ${error.message ?: "channel error"}")
            }
            if (!closed) handler.postDelayed(this, RETRY_INTERVAL_MS)
        }
    }

    init {
        handler.postDelayed(retryPump, RETRY_INTERVAL_MS)
        dispatchStatus("Verified Signal session attached to BLE GATT packet transport.")
    }

    /** Encrypts and queues a text message; no plaintext reaches the GATT callback. */
    fun sendText(message: String): Boolean {
        if (closed) return false
        return runCatching { link.sendText(message) }
            .getOrElse {
                dispatchStatus("Encrypted BLE send failed: ${it.message ?: "channel error"}")
                false
            }
    }

    /** Pass each raw GATT characteristic value here; packets are reassembled and authenticated. */
    fun receiveGattChunk(chunk: ByteArray): Boolean {
        if (closed || chunk.isEmpty()) return false
        return runCatching { link.receiveGattChunk(chunk.copyOf()) }
            .getOrElse {
                dispatchStatus("Encrypted BLE receive failed: ${it.message ?: "channel error"}")
                false
            }
    }

    fun pendingMessageCount(): Int = if (closed) 0 else link.pendingMessageCount()

    private fun dispatchStatus(message: String) {
        handler.post { if (!closed) onStatus(message) }
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(retryPump)
        link.close()
    }
}
