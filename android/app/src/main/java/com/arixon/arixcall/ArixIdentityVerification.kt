package com.arixon.arixcall

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest

/** Local identity-key fingerprint pinning. This is verification support, not message encryption. */
internal object ArixIdentityVerification {
    private const val PREFS = "arix_call_local"
    private const val PIN_KEY = "arix_e2ee_identity_pins_v1"

    fun fingerprint(identityKeyBase64: String): String {
        val raw = Base64.decode(identityKeyBase64, Base64.DEFAULT)
        require(raw.isNotEmpty()) { "Empty identity key" }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        return digest.joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
    }

    private fun load(context: Context): JSONObject {
        val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PIN_KEY, null) ?: return JSONObject()
        return runCatching { JSONObject(LocalVault.decrypt(context, encrypted) ?: "{}") }.getOrElse { JSONObject() }
    }

    fun pinnedFingerprint(context: Context, uid: String, deviceId: String): String? =
        load(context).optString("$uid:$deviceId", "").ifBlank { null }

    fun pin(context: Context, uid: String, deviceId: String, fingerprint: String, identityKeyBase64: String) {
        // Serialize identity changes with encrypt/decrypt/session operations.
        synchronized(ArixSignalProtocolClient) {
            require(uid.matches(Regex("[0-9]{10}"))) { "Invalid contact UID" }
            require(deviceId.isNotBlank() && fingerprint.isNotBlank()) { "Missing identity information" }

            // Update the Signal trust store first. Never save a matching fingerprint
            // if the underlying protocol identity could not be pinned successfully.
            ArixSignalProtocolStore.open(context).pinPeer(uid, identityKeyBase64)

            val pins = load(context).put("$uid:$deviceId", fingerprint)
            val encrypted = LocalVault.encrypt(context, pins.toString())
                ?: error("Could not protect the verified identity record")
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PIN_KEY, encrypted).apply()
        }
    }
}
