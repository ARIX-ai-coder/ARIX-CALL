package com.arixon.arixcall

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.security.SecureRandom
import java.util.UUID

/**
 * Creates and publishes public Signal Protocol prekeys.
 * All private serialized records remain encrypted with Android Keystore via LocalVault.
 * This class does not yet encrypt chat payloads; that is a later integration stage.
 */
internal object ArixE2eeKeyManager {
    private const val PREFS = "arix_call_local"
    private const val STATE_KEY = "arix_e2ee_state_v1"
    private const val BATCH_SIZE = 20
    private const val LOW_WATERMARK = 10
    private const val KYBER_PREKEY_ID = 1

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun save(context: Context, state: JSONObject) {
        val encrypted = LocalVault.encrypt(context, state.toString())
            ?: error("Could not encrypt E2EE private key storage")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(STATE_KEY, encrypted).apply()
    }

    private fun load(context: Context): JSONObject? {
        val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(STATE_KEY, null) ?: return null
        val decoded = LocalVault.decrypt(context, encrypted) ?: return null
        return JSONObject(decoded)
    }

    private fun newState(context: Context): JSONObject {
        val identity = IdentityKeyPair.generate()
        val signedPair = ECKeyPair.generate()
        val signedId = 1
        val signature = identity.getPrivateKey().calculateSignature(signedPair.publicKey.serialize())
        val signedRecord = SignedPreKeyRecord(signedId, System.currentTimeMillis(), signedPair, signature)
        return JSONObject()
            .put("device_id", UUID.randomUUID().toString())
            .put("registration_id", SecureRandom().nextInt(16380) + 1)
            .put("identity_pair", b64(identity.serialize()))
            .put("signed_prekey_id", signedId)
            .put("signed_prekey_record", b64(signedRecord.serialize()))
            .put("kyber_prekey_id", KYBER_PREKEY_ID)
            .put("kyber_prekey_record", createKyberRecord(identity, KYBER_PREKEY_ID))
            .put("next_prekey_id", 1)
            .put("pending_prekeys", JSONArray())
            .put("private_prekeys", JSONArray())
    }

    private fun createKyberRecord(identity: IdentityKeyPair, keyId: Int): String {
        val pair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val signature = identity.getPrivateKey().calculateSignature(pair.publicKey.serialize())
        return b64(KyberPreKeyRecord(keyId, System.currentTimeMillis(), pair, signature).serialize())
    }

    private fun ensureKyberRecord(state: JSONObject) {
        if (state.has("kyber_prekey_record") && state.has("kyber_prekey_id")) return
        val identity = IdentityKeyPair(Base64.decode(state.getString("identity_pair"), Base64.NO_WRAP))
        state.put("kyber_prekey_id", KYBER_PREKEY_ID)
        state.put("kyber_prekey_record", createKyberRecord(identity, KYBER_PREKEY_ID))
    }

    private fun makeOneTimePrekeys(state: JSONObject) {
        val pending = state.optJSONArray("pending_prekeys") ?: JSONArray()
        val privateRecords = state.optJSONArray("private_prekeys") ?: JSONArray()
        var nextId = state.optInt("next_prekey_id", 1)
        repeat(BATCH_SIZE) {
            val pair = ECKeyPair.generate()
            val record = PreKeyRecord(nextId, pair)
            pending.put(
                JSONObject()
                    .put("key_id", nextId)
                    .put("public_key", b64(pair.publicKey.serialize()))
            )
            // Retain private one-time records locally; the server receives only public keys.
            privateRecords.put(
                JSONObject().put("key_id", nextId).put("record", b64(record.serialize()))
            )
            nextId += 1
        }
        state.put("next_prekey_id", nextId)
        state.put("pending_prekeys", pending)
        state.put("private_prekeys", privateRecords)
    }

    private fun publish(context: Context, api: String, token: String, state: JSONObject): JSONObject {
        val identity = IdentityKeyPair(state.getString("identity_pair").let { Base64.decode(it, Base64.NO_WRAP) })
        val signedRecord = SignedPreKeyRecord(
            Base64.decode(state.getString("signed_prekey_record"), Base64.NO_WRAP)
        )
        val pending = state.optJSONArray("pending_prekeys") ?: JSONArray()
        val kyberRecord = KyberPreKeyRecord(Base64.decode(state.getString("kyber_prekey_record"), Base64.NO_WRAP))
        val oneTime = JSONArray()
        for (i in 0 until pending.length()) {
            val item = pending.getJSONObject(i)
            oneTime.put(
                JSONObject()
                    .put("key_id", item.getInt("key_id"))
                    .put("public_key", item.getString("public_key"))
            )
        }
        val body = JSONObject()
            .put("device_id", state.getString("device_id"))
            .put("registration_id", state.getInt("registration_id"))
            .put("identity_key", b64(identity.getPublicKey().serialize()))
            .put("signed_prekey_id", state.getInt("signed_prekey_id"))
            .put("signed_prekey", b64(signedRecord.getKeyPair().publicKey.serialize()))
            .put("signed_prekey_signature", b64(signedRecord.getSignature()))
            .put("kyber_prekey_id", state.getInt("kyber_prekey_id"))
            .put("kyber_prekey", b64(kyberRecord.getKeyPair().publicKey.serialize()))
            .put("kyber_prekey_signature", b64(kyberRecord.getSignature()))
            .put("one_time_prekeys", oneTime)
        return ArixApi.request(api, "/e2ee/prekeys/publish", "POST", body, token)
    }

    /** Call from an IO dispatcher after ARIX account authentication. */
    @Synchronized
    fun ensurePublished(context: Context, api: String, token: String): String {
        require(token.isNotBlank()) { "Sign in before registering E2EE device keys." }
        require(api.startsWith("https://")) { "A secure HTTPS API URL is required." }
        val state = runCatching { load(context) }.getOrNull() ?: newState(context)
        ensureKyberRecord(state)
        save(context, state)

        // First publish the stable identity/signed-prekey and any keys left pending after a failure.
        var response = publish(context, api, token, state)
        state.put("pending_prekeys", JSONArray())
        save(context, state)

        if (response.optInt("one_time_prekeys_available") < LOW_WATERMARK) {
            makeOneTimePrekeys(state)
            save(context, state)
            response = publish(context, api, token, state)
            state.put("pending_prekeys", JSONArray())
            save(context, state)
        }
        return "Device keys registered • ${response.optInt("one_time_prekeys_available")} one-time prekeys available. Chat encryption is not enabled yet."
    }
}
