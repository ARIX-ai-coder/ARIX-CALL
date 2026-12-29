package com.arixon.arixcall

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.KyberPreKeyStore
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyStore
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyStore
import java.util.UUID

/**
 * Durable libsignal stores. Every serialized private/session record is persisted only
 * inside LocalVault-encrypted preferences; the backend receives public prekeys/ciphertext.
 */
internal class ArixSignalProtocolStore private constructor(
    private val context: Context,
    private val state: JSONObject
) : SignalProtocolStore {

    companion object {
        private const val PREFS = "arix_call_local"
        private const val STATE_KEY = "arix_e2ee_state_v1"
        private fun enc(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
        private fun dec(value: String) = Base64.decode(value, Base64.NO_WRAP)

        fun open(context: Context): ArixSignalProtocolStore {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val encrypted = prefs.getString(STATE_KEY, null)
                ?: error("E2EE device keys are not registered on this device.")
            val plain = LocalVault.decrypt(context, encrypted)
                ?: error("Could not unlock the local E2EE key store.")
            return ArixSignalProtocolStore(context.applicationContext, JSONObject(plain))
        }
    }

    private fun persist() {
        val encrypted = LocalVault.encrypt(context, state.toString())
            ?: error("Could not protect Signal Protocol state.")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(STATE_KEY, encrypted).apply()
    }

    private fun objectAt(name: String): JSONObject {
        var value = state.optJSONObject(name)
        if (value == null) {
            value = JSONObject()
            state.put(name, value)
        }
        return value
    }

    private fun arrayAt(name: String): JSONArray {
        var value = state.optJSONArray(name)
        if (value == null) {
            value = JSONArray()
            state.put(name, value)
        }
        return value
    }

    private fun addressKey(address: SignalProtocolAddress) = "${address.name}:${address.deviceId}"

    override fun getIdentityKeyPair(): IdentityKeyPair =
        IdentityKeyPair(dec(state.getString("identity_pair")))

    override fun getLocalRegistrationId(): Int = state.getInt("registration_id")

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val identities = objectAt("signal_remote_identities")
        val key = addressKey(address)
        val old = identities.optString(key, "")
        val fresh = enc(identityKey.serialize())
        identities.put(key, fresh)
        persist()
        return if (old.isBlank() || old == fresh) IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        else IdentityKeyStore.IdentityChange.REPLACED_EXISTING
    }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction
    ): Boolean {
        val trusted = objectAt("signal_trusted_identities")
        val pinned = trusted.optString(address.name, "")
        return pinned.isNotBlank() && pinned == enc(identityKey.serialize())
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? {
        val encoded = objectAt("signal_remote_identities").optString(addressKey(address), "")
        return if (encoded.isBlank()) null else IdentityKey(dec(encoded))
    }

    override fun loadPreKey(preKeyId: Int): PreKeyRecord {
        val keys = arrayAt("private_prekeys")
        for (i in 0 until keys.length()) {
            val item = keys.optJSONObject(i) ?: continue
            if (item.optInt("key_id", -1) == preKeyId) {
                return PreKeyRecord(dec(item.getString("record")))
            }
        }
        throw InvalidKeyIdException("No local prekey with ID $preKeyId")
    }

    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) {
        val keys = arrayAt("private_prekeys")
        val replacement = JSONArray()
        for (i in 0 until keys.length()) {
            val item = keys.optJSONObject(i) ?: continue
            if (item.optInt("key_id", -1) != preKeyId) replacement.put(item)
        }
        replacement.put(JSONObject().put("key_id", preKeyId).put("record", enc(record.serialize())))
        state.put("private_prekeys", replacement)
        persist()
    }

    override fun containsPreKey(preKeyId: Int): Boolean {
        val keys = arrayAt("private_prekeys")
        return (0 until keys.length()).any { keys.optJSONObject(it)?.optInt("key_id", -1) == preKeyId }
    }

    override fun removePreKey(preKeyId: Int) {
        val keys = arrayAt("private_prekeys")
        val replacement = JSONArray()
        for (i in 0 until keys.length()) {
            val item = keys.optJSONObject(i) ?: continue
            if (item.optInt("key_id", -1) != preKeyId) replacement.put(item)
        }
        state.put("private_prekeys", replacement)
        persist()
    }

    override fun loadSession(address: SignalProtocolAddress): SessionRecord {
        val encoded = objectAt("signal_sessions").optString(addressKey(address), "")
        return if (encoded.isBlank()) SessionRecord() else SessionRecord(dec(encoded))
    }

    override fun loadExistingSessions(addresses: MutableList<SignalProtocolAddress>): MutableList<SessionRecord> {
        return addresses.map { address ->
            if (!containsSession(address)) throw NoSessionException(address, "No session for $address")
            loadSession(address)
        }.toMutableList()
    }

    override fun getSubDeviceSessions(name: String): MutableList<Int> {
        val sessions = objectAt("signal_sessions")
        val prefix = "$name:"
        val result = mutableListOf<Int>()
        val iterator = sessions.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            if (key.startsWith(prefix)) key.substringAfterLast(':').toIntOrNull()?.let(result::add)
        }
        return result
    }

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        objectAt("signal_sessions").put(addressKey(address), enc(record.serialize()))
        persist()
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean =
        objectAt("signal_sessions").has(addressKey(address))

    override fun deleteSession(address: SignalProtocolAddress) {
        val sessions = objectAt("signal_sessions")
        sessions.remove(addressKey(address))
        persist()
    }

    override fun deleteAllSessions(name: String) {
        val sessions = objectAt("signal_sessions")
        val prefix = "$name:"
        val remove = mutableListOf<String>()
        val iterator = sessions.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            if (key.startsWith(prefix)) remove.add(key)
        }
        remove.forEach(sessions::remove)
        persist()
    }

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord {
        val record = SignedPreKeyRecord(dec(state.getString("signed_prekey_record")))
        if (record.id != signedPreKeyId) throw InvalidKeyIdException("Unknown signed prekey $signedPreKeyId")
        return record
    }

    override fun loadSignedPreKeys(): MutableList<SignedPreKeyRecord> =
        mutableListOf(SignedPreKeyRecord(dec(state.getString("signed_prekey_record"))))

    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) {
        state.put("signed_prekey_id", signedPreKeyId)
        state.put("signed_prekey_record", enc(record.serialize()))
        persist()
    }

    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean =
        state.optInt("signed_prekey_id", -1) == signedPreKeyId

    override fun removeSignedPreKey(signedPreKeyId: Int) {
        if (containsSignedPreKey(signedPreKeyId)) {
            state.remove("signed_prekey_record")
            state.remove("signed_prekey_id")
            persist()
        }
    }

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord {
        val record = KyberPreKeyRecord(dec(state.getString("kyber_prekey_record")))
        if (record.id != kyberPreKeyId) throw InvalidKeyIdException("Unknown Kyber prekey $kyberPreKeyId")
        return record
    }

    override fun loadKyberPreKeys(): MutableList<KyberPreKeyRecord> =
        mutableListOf(KyberPreKeyRecord(dec(state.getString("kyber_prekey_record"))))

    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) {
        state.put("kyber_prekey_id", kyberPreKeyId)
        state.put("kyber_prekey_record", enc(record.serialize()))
        persist()
    }

    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean =
        state.optInt("kyber_prekey_id", -1) == kyberPreKeyId

    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        val used = arrayAt("signal_used_kyber_tuples")
        val tuple = "$kyberPreKeyId:$signedPreKeyId:${enc(baseKey.serialize())}"
        if ((0 until used.length()).any { used.optString(it) == tuple }) {
            throw ReusedBaseKeyException()
        }
        used.put(tuple)
        persist()
    }

    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? {
        val key = "${addressKey(sender)}:${distributionId}"
        val encoded = objectAt("signal_sender_keys").optString(key, "")
        return if (encoded.isBlank()) null else SenderKeyRecord(dec(encoded))
    }

    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) {
        val key = "${addressKey(sender)}:${distributionId}"
        objectAt("signal_sender_keys").put(key, enc(record.serialize()))
        persist()
    }

    /**
     * True only when the pinned identity, the identity accepted by Signal's
     * session store, and the device-1 session are all present and consistent.
     * A stale session must never be treated as verified after a key change.
     */
    fun hasVerifiedPeerSession(uid: String): Boolean {
        if (!uid.matches(Regex("^[0-9]{10}$"))) return false
        val pinned = objectAt("signal_trusted_identities").optString(uid, "")
        val accepted = objectAt("signal_remote_identities").optString("$uid:1", "")
        val session = objectAt("signal_sessions").optString("$uid:1", "")
        return pinned.isNotBlank() &&
            accepted.isNotBlank() &&
            session.isNotBlank() &&
            pinned == accepted
    }

    /** Call only after the displayed fingerprint was compared independently by the user. */
    fun pinPeer(uid: String, identityKeyBase64: String) {
        require(uid.matches(Regex("^[0-9]{10}$")))
        val raw = Base64.decode(identityKeyBase64, Base64.DEFAULT)
        require(raw.isNotEmpty()) { "Peer identity key is empty." }

        val trusted = objectAt("signal_trusted_identities")
        val encodedIdentity = enc(raw)
        val previousIdentity = trusted.optString(uid, "")

        // A changed identity must not inherit an existing Signal session.
        if (previousIdentity.isNotBlank() && previousIdentity != encodedIdentity) {
            deleteAllSessions(uid)
            objectAt("signal_remote_identities").remove("$uid:1")

            val senderKeys = objectAt("signal_sender_keys")
            val prefix = "$uid:1:"
            val keysToRemove = mutableListOf<String>()
            val iterator = senderKeys.keys()
            while (iterator.hasNext()) {
                val key = iterator.next()
                if (key.startsWith(prefix)) keysToRemove.add(key)
            }
            keysToRemove.forEach { senderKeys.remove(it) }
        }

        trusted.put(uid, encodedIdentity)
        persist()
    }
}
