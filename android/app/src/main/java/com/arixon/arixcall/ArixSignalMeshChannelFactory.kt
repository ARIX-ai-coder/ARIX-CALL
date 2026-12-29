package com.arixon.arixcall

import android.content.Context

/**
 * Creates a BLE mesh channel whose complete DATA and ACK frames are protected
 * by the peer's established Signal Protocol session.
 *
 * The supplied sendPacket callback must carry the returned opaque byte packet
 * over the already-connected BLE GATT link. Received packets must be passed to
 * the same channel's receivePacket method. No plaintext fallback is provided.
 *
 * A separate Signal session is required for each peer. Call reset/discard the
 * channel when the peer disconnects or identity verification is revoked.
 */
internal object ArixSignalMeshChannelFactory {
    fun create(
        context: Context,
        localUid: String,
        peerUid: String,
        sendPacket: (ByteArray) -> Boolean,
        onCiphertextReceived: (Long, ByteArray) -> Unit,
        onStatus: (String) -> Unit = {}
    ): ArixMeshReliableChannel {
        require(localUid.matches(Regex("^[0-9]{10}$"))) { "Your ARIX UID is invalid." }
        require(peerUid.matches(Regex("^[0-9]{10}$"))) { "Recipient UID is invalid." }
        require(localUid != peerUid) { "Cannot create a mesh session with yourself." }

        val sessionReady = synchronized(ArixSignalProtocolClient) {
            ArixSignalProtocolStore.open(context).hasVerifiedPeerSession(peerUid)
        }
        require(sessionReady) {
            "Verify the contact fingerprint and establish its Signal session before opening BLE mesh chat."
        }

        return ArixMeshReliableChannel(
            sealFrame = { frame ->
                ArixSignalProtocolClient.encryptBytes(context, localUid, peerUid, frame)
            },
            openFrame = { protectedPacket ->
                runCatching {
                    ArixSignalProtocolClient.decryptBytes(
                        context, localUid, peerUid, protectedPacket
                    )
                }.getOrNull()
            },
            sendPacket = sendPacket,
            onCiphertextReceived = onCiphertextReceived,
            onStatus = onStatus
        )
    }
}
