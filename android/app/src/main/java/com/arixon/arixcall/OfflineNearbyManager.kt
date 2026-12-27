package com.arixon.arixcall

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.util.concurrent.ConcurrentHashMap

/**
 * Local peer transport foundation for Sector 2.
 *
 * Nearby Connections establishes an encrypted device-to-device channel and
 * supplies a short authentication code that both users must compare before
 * accepting. No Render/backend signaling is used by this transport.
 *
 * UI must explicitly call acceptConnection/rejectConnection after the users
 * compare the authentication code. Never auto-accept an incoming request.
 */
internal class OfflineNearbyManager(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onPeerFound: (endpointId: String, endpointName: String) -> Unit,
    private val onPeerLost: (endpointId: String) -> Unit,
    private val onIncomingRequest: (endpointId: String, endpointName: String, authenticationCode: String) -> Unit,
    private val onConnected: (endpointId: String) -> Unit,
    private val onPeerDisconnected: (endpointId: String) -> Unit,
    private val onTextReceived: (endpointId: String, text: String) -> Unit,
    private val hasSeenRoomMessage: (messageId: String) -> Boolean,
    private val onRoomMessage: (messageId: String, senderName: String, text: String, isMine: Boolean) -> Boolean
) {
    companion object {
        // Stable app-specific service ID; not an account identifier or secret.
        const val SERVICE_ID = "com.arixon.arixcall.offline"
        private const val MAX_ROOM_TTL = 4
        private const val MAX_ROOM_BODY_BYTES = 4096
    }

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)
    private val peers = ConcurrentHashMap<String, String>()
    private val connectedPeers = ConcurrentHashMap.newKeySet<String>()
    private val seenRoomMessageIds = ConcurrentHashMap.newKeySet<String>()
    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull() ?: return
            if (text.startsWith("ARIXROOM|")) {
                val parts = text.split('|', limit = 5)
                if (parts.size != 5) return
                val messageId = parts[1]
                val ttl = parts[2].toIntOrNull() ?: return
                val senderName = parts[3].take(24).replace("|", " ").ifBlank { "Nearby user" }
                val body = parts[4]
                if (!messageId.matches(Regex("[0-9a-fA-F-]{36}"))) return
                if (ttl !in 0..MAX_ROOM_TTL || body.isBlank()) return
                if (body.toByteArray(Charsets.UTF_8).size > MAX_ROOM_BODY_BYTES) return
                if (!seenRoomMessageIds.add(messageId)) return
                // The database is authoritative across restarts. If its lookup fails,
                // fail closed and allow a later retransmission to retry.
                val alreadyStored = runCatching { hasSeenRoomMessage(messageId) }.getOrDefault(true)
                if (alreadyStored) {
                    seenRoomMessageIds.remove(messageId)
                    return
                }
                // Persist before relaying: a relay must never forward a message it cannot
                // deduplicate after restart. Roll back the in-memory marker if persistence
                // fails so a later retransmission can retry instead of being dropped forever.
                val stored = runCatching { onRoomMessage(messageId, senderName, body, false) }.getOrDefault(false)
                if (!stored) {
                    seenRoomMessageIds.remove(messageId)
                    return
                }
                if (ttl > 0) {
                    val forwarded = "ARIXROOM|$messageId|${ttl - 1}|$senderName|$body"
                    connectedPeers.filter { it != endpointId }.forEach { peerId ->
                        client.sendPayload(peerId, Payload.fromBytes(forwarded.toByteArray(Charsets.UTF_8)))
                    }
                }
                return
            }
            onTextReceived(endpointId, text)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.FAILURE) {
                onStatus("Local message transfer failed. Please retry.")
            }
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            // Authentication code is shown to both devices. UI must ask for explicit
            // user confirmation before calling acceptConnection.
            onIncomingRequest(endpointId, info.endpointName, info.authenticationDigits)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                onStatus("Encrypted local connection established.")
                connectedPeers.add(endpointId)
                onConnected(endpointId)
            } else {
                onStatus("Local connection was not accepted or could not be established.")
                peers.remove(endpointId)
            }
        }

        override fun onDisconnected(endpointId: String) {
            peers.remove(endpointId)
            connectedPeers.remove(endpointId)
            onPeerDisconnected(endpointId)
            onStatus("Peer disconnected.")
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            peers[endpointId] = info.endpointName
            onPeerFound(endpointId, info.endpointName)
        }

        override fun onEndpointLost(endpointId: String) {
            peers.remove(endpointId)
            onPeerLost(endpointId)
        }
    }

    fun startAdvertising(displayName: String) {
        val name = displayName.trim().take(24).ifBlank { "ARIX CALL user" }
        client.startAdvertising(
            name,
            SERVICE_ID,
            lifecycleCallback,
            com.google.android.gms.nearby.connection.AdvertisingOptions.Builder()
                .setStrategy(Strategy.P2P_CLUSTER)
                .build()
        ).addOnSuccessListener { onStatus("Visible to nearby ARIX CALL devices.") }
            .addOnFailureListener { error -> onStatus("Could not start nearby visibility: ${error.localizedMessage ?: "unknown error"}") }
    }

    fun stopAdvertising() {
        client.stopAdvertising()
        onStatus("Nearby visibility stopped.")
    }

    fun startDiscovery() {
        client.startDiscovery(
            SERVICE_ID,
            discoveryCallback,
            com.google.android.gms.nearby.connection.DiscoveryOptions.Builder()
                .setStrategy(Strategy.P2P_CLUSTER)
                .build()
        ).addOnSuccessListener { onStatus("Searching for nearby ARIX CALL users…") }
            .addOnFailureListener { error -> onStatus("Nearby search failed: ${error.localizedMessage ?: "unknown error"}") }
    }

    fun stopDiscovery() {
        client.stopDiscovery()
        onStatus("Nearby search stopped.")
    }

    fun requestConnection(endpointId: String, displayName: String) {
        client.requestConnection(displayName.take(24), endpointId, lifecycleCallback)
            .addOnFailureListener { error -> onStatus("Connection request failed: ${error.localizedMessage ?: "unknown error"}") }
    }

    fun acceptConnection(endpointId: String) {
        client.acceptConnection(endpointId, payloadCallback)
            .addOnFailureListener { error -> onStatus("Could not accept request: ${error.localizedMessage ?: "unknown error"}") }
    }

    fun rejectConnection(endpointId: String) {
        client.rejectConnection(endpointId)
            .addOnFailureListener { error -> onStatus("Could not reject request: ${error.localizedMessage ?: "unknown error"}") }
    }

    fun sendText(endpointId: String, text: String) {
        require(text.isNotBlank()) { "Message cannot be empty." }
        client.sendPayload(endpointId, Payload.fromBytes(text.toByteArray(Charsets.UTF_8)))
            .addOnFailureListener { error -> onStatus("Message send failed: ${error.localizedMessage ?: "unknown error"}") }
    }

    fun sendPublicRoomMessage(senderName: String, text: String): String? {
        require(text.isNotBlank()) { "Message cannot be empty." }
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_ROOM_BODY_BYTES) { "Public room message is too large." }
        val targets = connectedPeers.toList()
        if (targets.isEmpty()) {
            onStatus("Connect to at least one nearby ARIX user before posting.")
            return null
        }
        val messageId = java.util.UUID.randomUUID().toString()
        seenRoomMessageIds.add(messageId)
        val safeSender = senderName.trim().take(24).ifBlank { "ARIX user" }.replace("|", " ")
        val packet = "ARIXROOM|$messageId|4|$safeSender|$text"
        val payload = Payload.fromBytes(packet.toByteArray(Charsets.UTF_8))
        targets.forEach { peerId ->
            client.sendPayload(peerId, payload)
                .addOnFailureListener { error ->
                    onStatus("Public room delivery to one nearby device failed: ${error.localizedMessage ?: "unknown error"}")
                }
        }
        return messageId
    }

    fun disconnect(endpointId: String) {
        connectedPeers.remove(endpointId)
        client.disconnectFromEndpoint(endpointId)
    }

    fun stopAll() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        peers.clear()
        connectedPeers.clear()
        seenRoomMessageIds.clear()
    }
}
