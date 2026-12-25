package com.arixon.arixcall

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class ArixChatMessage(
    val id: String,
    val sender: String,
    val text: String,
    val time: Long,
    val status: String = "sent"
)

private val ChatGold = Color(0xFFD8AE55)
private val ChatPanel = Color(0xFF171717)
private val ChatMuted = Color(0xFF999999)

private fun loadArixLocalMessages(context: Context, peerUid: String): List<ArixChatMessage> {
    val prefs = context.getSharedPreferences("arix_call_local", Context.MODE_PRIVATE)
    val encrypted = prefs.getString("arix_e2ee_chat_$peerUid", null) ?: return emptyList()
    val raw = LocalVault.decrypt(context, encrypted) ?: return emptyList()
    val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        ArixChatMessage(
            item.optString("id"),
            item.optString("sender"),
            item.optString("text"),
            item.optLong("time"),
            item.optString("status", "sent")
        )
    }
}

private fun saveArixLocalMessages(context: Context, peerUid: String, messages: List<ArixChatMessage>) {
    val array = JSONArray()
    messages.takeLast(300).forEach { message ->
        array.put(
            JSONObject()
                .put("id", message.id)
                .put("sender", message.sender)
                .put("text", message.text)
                .put("time", message.time)
                .put("status", message.status)
        )
    }
    val encrypted = LocalVault.encrypt(context, array.toString()) ?: return
    context.getSharedPreferences("arix_call_local", Context.MODE_PRIVATE)
        .edit().putString("arix_e2ee_chat_$peerUid", encrypted).apply()
}

@Composable
internal fun ChatScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("arix_call_local", Context.MODE_PRIVATE) }
    val accountJson = remember { LocalVault.decrypt(context, prefs.getString("arix_account_encrypted", null)) }
    val account = remember { runCatching { JSONObject(accountJson ?: "{}") }.getOrNull() }
    val token = account?.optString("token", "").orEmpty()
    val ownId = account?.optString("arixId", "").orEmpty()
    val apiUrl = prefs.getString("arix_api_url", "").orEmpty()
    val scope = rememberCoroutineScope()

    var peerInput by remember { mutableStateOf("") }
    var peerName by remember { mutableStateOf("") }
    var room by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Enter another user's 10-digit UID. Contact acceptance is required.") }
    var busy by remember { mutableStateOf(false) }
    var e2eeSessionReady by remember { mutableStateOf(false) }
    val messages = remember { mutableStateListOf<ArixChatMessage>() }

    var e2eeKeyStatus by remember { mutableStateOf("Device encryption keys not registered yet.") }
    var ownE2eeKeysReady by remember { mutableStateOf(false) }
    var keyRegistrationRetry by remember { mutableStateOf(0) }
    var identityFingerprint by remember { mutableStateOf("") }
    var identityDeviceId by remember { mutableStateOf("") }
    var identityKeyBase64 by remember { mutableStateOf("") }
    var identityStatus by remember { mutableStateOf("Contact identity has not been checked.") }
    var identityCanPin by remember { mutableStateOf(false) }

    fun addMessage(item: ArixChatMessage) {
        if (messages.none { it.id == item.id }) messages.add(item)
        saveArixLocalMessages(context, peerInput, messages)
    }

    suspend fun establishVerifiedSession() {
        status = "Verifying prekeys and establishing Signal session..."
        val result = withContext(Dispatchers.IO) {
            runCatching {
                ArixSignalProtocolClient.establishSession(context, apiUrl, token, ownId, peerInput)
            }
        }
        result.fold(
            {
                e2eeSessionReady = true
                status = "Signal session ready • encrypted chat enabled on this device."
            },
            { error ->
                e2eeSessionReady = false
                status = error.message ?: "Could not establish encrypted session."
            }
        )
    }

    LaunchedEffect(token, apiUrl, keyRegistrationRetry) {
        ownE2eeKeysReady = false
        if (token.isNotBlank() && apiUrl.startsWith("https://")) {
            e2eeKeyStatus = "Registering device identity and public prekeys..."
            val result = withContext(Dispatchers.IO) {
                runCatching { ArixE2eeKeyManager.ensurePublished(context, apiUrl, token) }
            }
            e2eeKeyStatus = result.fold(
                { ownE2eeKeysReady = true; "Signal device keys registered and stored locally." },
                { ownE2eeKeysReady = false; "E2EE key registration failed: " + (it.message ?: "unknown error") }
            )
        }
    }

    LaunchedEffect(room, peerInput, token, apiUrl) {
        e2eeSessionReady = false
        identityCanPin = false
        identityFingerprint = ""
        identityKeyBase64 = ""
        if (room.isNotBlank() && peerInput.length == 10 && token.isNotBlank() && apiUrl.startsWith("https://")) {
            messages.clear()
            messages.addAll(loadArixLocalMessages(context, peerInput))
            identityStatus = "Checking contact device identity..."
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val response = ArixApi.request(apiUrl, "/e2ee/devices/$peerInput", "GET", token = token)
                    val devices = response.optJSONArray("devices") ?: JSONArray()
                    require(devices.length() > 0) { "Contact has not registered an E2EE device yet." }
                    val device = devices.getJSONObject(0)
                    val deviceId = device.getString("device_id")
                    val identityKey = device.getString("identity_key")
                    val fingerprint = ArixIdentityVerification.fingerprint(identityKey)
                    Triple(deviceId, identityKey, fingerprint)
                }
            }
            result.fold(
                { value ->
                    identityDeviceId = value.first
                    identityKeyBase64 = value.second
                    identityFingerprint = value.third
                    val pinned = ArixIdentityVerification.pinnedFingerprint(context, peerInput, value.first)
                    identityCanPin = pinned != value.third
                    identityStatus = when {
                        pinned == null -> "New identity. Compare this fingerprint with your contact before trusting it."
                        pinned == value.third -> "Verified identity: fingerprint matches your saved record."
                        else -> "WARNING: Identity key changed. Do not trust it until independently verified again."
                    }
                    if (pinned == value.third) establishVerifiedSession()
                },
                { error ->
                    identityStatus = "Identity check unavailable: " + (error.message ?: "unknown error")
                    status = "Encrypted chat is locked until the contact identity can be checked."
                }
            )
        }
    }

    // The encrypted history endpoint is polled while this conversation is open.
    // Plaintext WebSocket chat is deliberately not used by this screen.
    LaunchedEffect(room, e2eeSessionReady, token, apiUrl, peerInput) {
        if (room.isNotBlank() && e2eeSessionReady && token.isNotBlank()) {
            while (true) {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        ArixEncryptedMessageTransport.history(apiUrl, token, peerInput, 150)
                    }
                }
                result.onSuccess { history ->
                    for (i in 0 until history.length()) {
                        val item = history.optJSONObject(i) ?: continue
                        val messageId = item.optString("id")
                        val senderUid = item.optString("sender_uid")
                        if (messageId.isBlank()) continue
                        val existingIndex = messages.indexOfFirst { it.id == messageId }
                        val readAt = item.optLong("read_at", 0L)
                        val deliveredAt = item.optLong("delivered_at", 0L)
                        if (senderUid == ownId) {
                            if (existingIndex >= 0) {
                                val current = messages[existingIndex]
                                val newStatus = if (readAt > 0) "read" else if (deliveredAt > 0) "delivered" else current.status
                                if (newStatus != current.status) messages[existingIndex] = current.copy(status = newStatus)
                            }
                            continue
                        }
                        if (existingIndex >= 0) continue
                        runCatching {
                            val plaintext = ArixSignalProtocolClient.decrypt(
                                context, ownId, peerInput, item.getString("ciphertext")
                            )
                            addMessage(
                                ArixChatMessage(
                                    messageId,
                                    senderUid.ifBlank { peerInput },
                                    plaintext,
                                    item.optLong("created_at"),
                                    "read"
                                )
                            )
                            withContext(Dispatchers.IO) {
                                ArixEncryptedMessageTransport.acknowledge(apiUrl, token, messageId, true)
                            }
                        }.onFailure { error ->
                            status = "Encrypted message could not be verified/decrypted: ${error.message ?: "protocol error"}"
                        }
                    }
                    saveArixLocalMessages(context, peerInput, messages)
                }.onFailure { error ->
                    status = "Encrypted sync unavailable: ${error.message ?: "network error"}"
                }
                delay(3000)
            }
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("ARIX • PRIVATE CHAT", color = ChatGold, fontSize = 11.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
        Text(e2eeKeyStatus, color = ChatMuted, fontSize = 10.sp)
        if (token.isNotBlank() && !ownE2eeKeysReady) {
            TextButton(onClick = { keyRegistrationRetry++ }) {
                Text("Retry secure device setup", color = ChatGold)
            }
        }

        if (token.isBlank()) {
            Surface(color = ChatPanel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Sign in required", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("Open Your Profile and sign in to an ARIX account before starting a chat.", color = ChatMuted, fontSize = 12.sp)
                }
            }
        } else if (room.isBlank()) {
            Text("Signed in as @$ownId", color = ChatMuted, fontSize = 12.sp)
            OutlinedTextField(
                value = peerInput,
                onValueChange = { peerInput = it.filter(Char::isDigit).take(10) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Recipient 10-digit UID") }
            )
            Button(
                onClick = {
                    busy = true
                    status = "Finding ARIX account and opening conversation..."
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                ArixApi.request(
                                    apiUrl, "/chats/open", "POST",
                                    JSONObject().put("peer_uid", peerInput.trim()), token
                                )
                            }
                        }
                        busy = false
                        result.fold(
                            { response ->
                                room = response.optString("room")
                                peerName = response.optJSONObject("peer")?.optString("display_name").orEmpty()
                                status = if (room.isNotBlank()) "Conversation opened. Checking identity..." else "Server did not return a conversation."
                            },
                            { error -> status = "Could not open chat: ${error.message ?: "Check server and UID."}" }
                        )
                    }
                },
                enabled = !busy && ownE2eeKeysReady && peerInput.trim().length == 10 && apiUrl.startsWith("https://"),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = ChatGold, contentColor = Color(0xFF090909))
            ) {
                Text(if (busy) "Please wait..." else "Open accepted contact chat", fontWeight = FontWeight.Bold)
            }
            Text("Chat opens only after the recipient accepts your contact request.", color = ChatMuted, fontSize = 11.sp)
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text(peerName.ifBlank { peerInput }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(status, color = ChatMuted, fontSize = 11.sp)
                }
                TextButton(onClick = {
                    room = ""
                    e2eeSessionReady = false
                    messages.clear()
                    status = "Choose a contact."
                }) { Text("Back", color = ChatGold) }
            }

            Surface(color = ChatPanel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("CONTACT IDENTITY • SHA-256", color = ChatGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(identityStatus, color = if (identityStatus.startsWith("WARNING")) Color(0xFFFFB36B) else ChatMuted, fontSize = 11.sp)
                    if (identityFingerprint.isNotBlank()) {
                        Text(identityFingerprint, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "Compare the full code with your contact through a separate trusted channel. Never approve a changed key without re-verifying it.",
                            color = ChatMuted, fontSize = 10.sp
                        )
                    }
                    if (identityCanPin && identityKeyBase64.isNotBlank()) {
                        TextButton(onClick = {
                            scope.launch {
                                runCatching {
                                    ArixIdentityVerification.pin(
                                        context, peerInput, identityDeviceId, identityFingerprint, identityKeyBase64
                                    )
                                }.onSuccess {
                                    identityCanPin = false
                                    identityStatus = "Identity fingerprint manually verified and pinned."
                                    establishVerifiedSession()
                                }.onFailure { error ->
                                    identityStatus = "Could not save verification: ${error.message ?: "unknown error"}"
                                }
                            }
                        }) { Text("I compared it and verified this identity", color = ChatGold) }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    val mine = message.sender.equals(ownId, ignoreCase = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Surface(
                            color = if (mine) Color(0xFF3A2D18) else ChatPanel,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.widthIn(max = 290.dp)
                        ) {
                            Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                                if (!mine) Text("@${message.sender}", color = ChatGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(message.text, color = Color.White, fontSize = 14.sp)
                                Text(
                                    if (mine) when (message.status) {
                                        "read" -> "Read"
                                        "delivered" -> "Delivered"
                                        else -> "Sent"
                                    } else "Received",
                                    color = ChatMuted, fontSize = 9.sp
                                )
                            }
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(4000) },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Encrypted message...") },
                    maxLines = 4
                )
                Button(
                    onClick = {
                        val value = draft.trim()
                        if (value.isNotEmpty() && e2eeSessionReady) {
                            busy = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val ciphertext = ArixSignalProtocolClient.encrypt(context, ownId, peerInput, value)
                                        val clientId = ArixEncryptedMessageTransport.newClientMessageId()
                                        val response = ArixEncryptedMessageTransport.send(
                                            apiUrl, token, peerInput, clientId, ciphertext
                                        )
                                        Triple(response.optString("id"), clientId, response.optLong("created_at"))
                                    }
                                }
                                busy = false
                                result.fold(
                                    { sent ->
                                        if (sent.first.isNotBlank()) {
                                            addMessage(ArixChatMessage(sent.first, ownId, value, sent.third, "sent"))
                                            draft = ""
                                            status = "Encrypted message sent."
                                        } else status = "Server did not confirm message storage."
                                    },
                                    { error -> status = "Encrypted send failed: ${error.message ?: "unknown error"}" }
                                )
                            }
                        }
                    },
                    enabled = draft.isNotBlank() && e2eeSessionReady && !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = ChatGold, contentColor = Color(0xFF090909))
                ) { Text("Send") }
            }
            Text(
                if (e2eeSessionReady) "Signal Protocol encryption active for this verified device session."
                else "Sending is locked. Verify the contact fingerprint to establish a secure session.",
                color = if (e2eeSessionReady) ChatMuted else Color(0xFFFFC46B),
                fontSize = 10.sp
            )
        }
        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = ChatGold)
        if (room.isBlank()) Text(status, color = ChatMuted, fontSize = 11.sp)
    }
}
