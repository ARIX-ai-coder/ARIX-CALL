package com.arixon.arixcall

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID

/**
 * Transport for already-encrypted Signal payloads.
 *
 * This class deliberately does not encrypt or decrypt. Callers must pass an
 * authenticated Signal Protocol ciphertext envelope produced locally. The
 * legacy plaintext chat remains separate until a complete Signal session
 * implementation is integrated and verified on two devices.
 */
internal object ArixEncryptedMessageTransport {
    private fun requireSecureApi(api: String, token: String) {
        require(api.startsWith("https://")) { "Encrypted messaging requires HTTPS." }
        require(token.isNotBlank()) { "Sign in before using encrypted messaging." }
    }

    private fun requireUid(uid: String) {
        require(uid.matches(Regex("^[0-9]{10}$"))) { "Recipient UID must contain 10 digits." }
    }

    private fun requireCiphertext(ciphertext: String) {
        require(ciphertext.length in 24..22000) { "Encrypted payload size is invalid." }
        require(ciphertext.matches(Regex("^[A-Za-z0-9_-]+$"))) {
            "Ciphertext must use URL-safe Base64 encoding."
        }
    }

    fun newClientMessageId(): String = UUID.randomUUID().toString().replace("-", "")

    /** Upload ciphertext only. Plaintext must never be passed to this method. */
    fun send(
        api: String,
        token: String,
        recipientUid: String,
        clientMessageId: String,
        ciphertextBase64Url: String
    ): JSONObject {
        requireSecureApi(api, token)
        requireUid(recipientUid)
        require(clientMessageId.matches(Regex("^[A-Za-z0-9_-]{12,80}$"))) {
            "Invalid client message ID."
        }
        requireCiphertext(ciphertextBase64Url)
        val body = JSONObject()
            .put("recipient_uid", recipientUid)
            .put("client_message_id", clientMessageId)
            .put("ciphertext", ciphertextBase64Url)
        return ArixApi.request(api, "/e2ee/messages", "POST", body, token)
    }

    /** Fetch ciphertext envelopes for local Signal decryption. */
    fun inbox(api: String, token: String, limit: Int = 100): JSONArray {
        requireSecureApi(api, token)
        val safeLimit = limit.coerceIn(1, 200)
        return ArixApi.request(api, "/e2ee/messages/inbox?limit=$safeLimit", "GET", token = token)
            .optJSONArray("messages") ?: JSONArray()
    }

    /** Fetch the encrypted history for one accepted contact. */
    fun history(api: String, token: String, peerUid: String, limit: Int = 100): JSONArray {
        requireSecureApi(api, token)
        requireUid(peerUid)
        val safeLimit = limit.coerceIn(1, 200)
        return ArixApi.request(
            api, "/e2ee/messages/with/$peerUid?limit=$safeLimit", "GET", token = token
        ).optJSONArray("messages") ?: JSONArray()
    }

    fun acknowledge(api: String, token: String, messageId: String, read: Boolean): JSONObject {
        requireSecureApi(api, token)
        require(messageId.matches(Regex("^[A-Za-z0-9_-]{12,80}$"))) {
            "Invalid encrypted message ID."
        }
        val body = JSONObject().put("status", if (read) "read" else "delivered")
        return ArixApi.request(
            api, "/e2ee/messages/$messageId/receipt", "POST", body, token
        )
    }
}
