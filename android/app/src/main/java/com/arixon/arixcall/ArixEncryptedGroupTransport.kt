package com.arixon.arixcall

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Ciphertext-only group transport. It does not encrypt/decrypt payloads.
 * A future Signal group-session layer must supply authenticated ciphertext.
 */
internal object ArixEncryptedGroupTransport {
    private fun requireSecure(api: String, token: String) {
        require(api.startsWith("https://")) { "Encrypted group messaging requires HTTPS." }
        require(token.isNotBlank()) { "Sign in before using encrypted group messaging." }
    }

    private fun requireGroupId(groupId: String) {
        require(groupId.matches(Regex("^[A-Za-z0-9_-]{8,80}$"))) { "Invalid group ID." }
    }

    private fun requireCiphertext(value: String) {
        require(value.length in 24..22000 && value.matches(Regex("^[A-Za-z0-9_-]+$"))) {
            "Group ciphertext must be URL-safe Base64."
        }
    }

    fun newClientMessageId(): String = UUID.randomUUID().toString().replace("-", "")

    fun send(api: String, token: String, groupId: String, clientMessageId: String, ciphertext: String): JSONObject {
        requireSecure(api, token)
        requireGroupId(groupId)
        require(clientMessageId.matches(Regex("^[A-Za-z0-9_-]{12,80}$"))) { "Invalid message ID." }
        requireCiphertext(ciphertext)
        val body = JSONObject().put("client_message_id", clientMessageId).put("ciphertext", ciphertext)
        return ArixApi.request(api, "/e2ee/groups/$groupId/messages", "POST", body, token)
    }

    fun history(api: String, token: String, groupId: String, limit: Int = 100): JSONArray {
        requireSecure(api, token)
        requireGroupId(groupId)
        val safeLimit = limit.coerceIn(1, 200)
        return ArixApi.request(api, "/e2ee/groups/$groupId/messages?limit=$safeLimit", "GET", token = token)
            .optJSONArray("messages") ?: JSONArray()
    }

    fun acknowledge(api: String, token: String, messageId: String, read: Boolean): JSONObject {
        requireSecure(api, token)
        require(messageId.matches(Regex("^[A-Za-z0-9_-]{12,80}$"))) { "Invalid message ID." }
        val body = JSONObject().put("status", if (read) "read" else "delivered")
        return ArixApi.request(api, "/e2ee/groups/messages/$messageId/receipt", "POST", body, token)
    }
}
