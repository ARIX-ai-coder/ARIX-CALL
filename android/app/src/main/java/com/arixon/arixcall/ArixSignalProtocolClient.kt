package com.arixon.arixcall

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.PreKeyBundle
import java.nio.ByteBuffer

/**
 * Signal Protocol session operations for one registered device per ARIX UID.
 * A session is refused unless the remote identity fingerprint was manually pinned.
 */
internal object ArixSignalProtocolClient {
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.DEFAULT)
    private fun encode(value: ByteArray): String =
        Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun addresses(localUid: String, peerUid: String): Pair<SignalProtocolAddress, SignalProtocolAddress> {
        require(localUid.matches(Regex("^[0-9]{10}$"))) { "Your ARIX UID is invalid." }
        require(peerUid.matches(Regex("^[0-9]{10}$"))) { "Recipient UID is invalid." }
        return SignalProtocolAddress(localUid, 1) to SignalProtocolAddress(peerUid, 1)
    }

    @Synchronized
    fun establishSession(context: Context, api: String, token: String, localUid: String, peerUid: String) {
        require(api.startsWith("https://") && token.isNotBlank()) { "Secure sign-in is required." }
        val store = ArixSignalProtocolStore.open(context)
        val (local, remote) = addresses(localUid, peerUid)
        if (store.containsSession(remote)) return

        val response = ArixApi.request(api, "/e2ee/prekeys/$peerUid", "GET", token = token)
        val devices = response.optJSONArray("devices") ?: error("Contact has no registered E2EE device.")
        require(devices.length() > 0) { "Contact has no registered E2EE device." }
        // This first implementation intentionally supports one active device per contact.
        val device = devices.getJSONObject(0)
        val remoteIdentityB64 = device.getString("identity_key")
        val remoteDeviceId = device.getString("device_id")
        val fingerprint = ArixIdentityVerification.fingerprint(remoteIdentityB64)
        val pinned = ArixIdentityVerification.pinnedFingerprint(context, peerUid, remoteDeviceId)
        require(pinned != null && pinned == fingerprint) {
            "Verify the contact's full identity fingerprint before starting encrypted chat."
        }

        val identity = IdentityKey(decode(remoteIdentityB64))
        val signedPreKey = decode(device.getString("signed_prekey"))
        val signedSignature = decode(device.getString("signed_prekey_signature"))
        val identityPublic = identity.publicKey
        require(identityPublic.verifySignature(signedPreKey, signedSignature)) {
            "Contact signed-prekey signature is invalid."
        }

        val kyberBytes = device.optString("kyber_prekey", "")
        val kyberSignature = decode(device.optString("kyber_prekey_signature", ""))
        require(kyberBytes.isNotBlank() && kyberSignature.isNotEmpty()) {
            "Contact has not published a supported post-quantum prekey."
        }
        val kyberPublic = KEMPublicKey(decode(kyberBytes))
        require(identityPublic.verifySignature(kyberPublic.serialize(), kyberSignature)) {
            "Contact Kyber prekey signature is invalid."
        }

        val oneTime = device.optJSONObject("one_time_prekey")
        val preKeyId = oneTime?.optInt("key_id", -1) ?: PreKeyBundle.NULL_PRE_KEY_ID
        val preKeyPublic = oneTime?.optString("public_key")?.takeIf { it.isNotBlank() }?.let {
            ECPublicKey(decode(it))
        }
        val bundle = PreKeyBundle(
            device.getInt("registration_id"),
            1,
            preKeyId,
            preKeyPublic,
            device.getInt("signed_prekey_id"),
            ECPublicKey(signedPreKey),
            signedSignature,
            identity,
            device.getInt("kyber_prekey_id"),
            kyberPublic,
            kyberSignature
        )
        SessionBuilder(store, store, store, store, remote).process(bundle)
    }

    @Synchronized
    fun encrypt(
        context: Context,
        localUid: String,
        peerUid: String,
        plaintext: String
    ): String {
        require(plaintext.isNotEmpty()) { "Message is empty." }
        val store = ArixSignalProtocolStore.open(context)
        val (local, remote) = addresses(localUid, peerUid)
        require(store.containsSession(remote)) { "Secure session is not established yet." }
        val encrypted = SessionCipher(store, store, store, store, store, remote).encrypt(plaintext.toByteArray(Charsets.UTF_8))
        val serialized = encrypted.serialize()
        return encode(byteArrayOf(encrypted.type.toByte()) + serialized)
    }

    @Synchronized
    fun decrypt(
        context: Context,
        localUid: String,
        peerUid: String,
        ciphertextBase64Url: String
    ): String {
        val bytes = Base64.decode(ciphertextBase64Url, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        require(bytes.size > 2) { "Encrypted message is truncated." }
        val type = bytes[0].toInt() and 0xff
        val serialized = bytes.copyOfRange(1, bytes.size)
        val store = ArixSignalProtocolStore.open(context)
        val (local, remote) = addresses(localUid, peerUid)
        val cipher = SessionCipher(store, remote)
        val plaintext = when (type) {
            CiphertextMessage.PREKEY_TYPE -> cipher.decrypt(PreKeySignalMessage(serialized))
            CiphertextMessage.WHISPER_TYPE -> cipher.decrypt(SignalMessage(serialized))
            else -> error("Unsupported Signal message type: $type")
        }
        return String(plaintext, Charsets.UTF_8)
    }
}
