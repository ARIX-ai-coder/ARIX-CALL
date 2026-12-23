package com.arixon.arixcall

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private val CallGold = Color(0xFFD8AE55)
private val CallPanel = Color(0xFF171717)
private val CallMuted = Color(0xFF999999)
private val callHttp = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()

@Composable
internal fun CallScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("arix_call_local", Context.MODE_PRIVATE) }
    val session = remember { LocalVault.decrypt(context, prefs.getString("arix_account_encrypted", null)) }
    val account = remember { runCatching { JSONObject(session ?: "{}") }.getOrNull() }
    val token = account?.optString("token", "").orEmpty()
    val apiUrl = prefs.getString("arix_api_url", "https://arix-call-signaling-c2mp.onrender.com").orEmpty().trimEnd('/')
    val scope = rememberCoroutineScope()
    var room by remember { mutableStateOf("") }
    var joinInput by remember { mutableStateOf("") }
    var state by remember { mutableStateOf("Sign in to create or join an audio call.") }
    var busy by remember { mutableStateOf(false) }
    var socket by remember { mutableStateOf<WebSocket?>(null) }
    var engine by remember { mutableStateOf<ArixAudioEngine?>(null) }
    var peerPresent by remember { mutableStateOf(false) }
    var joined by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var speaker by remember { mutableStateOf(false) }
    var pendingRoom by remember { mutableStateOf("") }
    var videoMode by remember { mutableStateOf(false) }
    var cameraOn by remember { mutableStateOf(true) }

    fun sendSignal(packet: JSONObject) {
        socket?.send(packet.toString())
    }
    fun stopCall() {
        socket?.send(JSONObject().put("type", "hangup").toString())
        socket?.close(1000, "Call ended")
        socket = null
        engine?.release()
        engine = null
        joined = false
        peerPresent = false
        muted = false
        speaker = false
        room = ""
        state = "Call ended."
    }

    fun connect(roomCode: String) {
        if (token.isBlank()) { state = "Sign in from Your Profile first."; return }
        if (roomCode.length != 10) { state = "Invalid room code."; return }
        busy = true
        state = "Requesting authenticated room ticket..."
        room = roomCode
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val response = ArixApi.request(apiUrl, "/rooms/ticket", "POST", JSONObject().put("room", roomCode), token)
                    val ticket = response.getString("ticket")
                    val wsUrl = apiUrl.replaceFirst("https://", "wss://") + "/ws/$roomCode"
                    val wsRequest = Request.Builder().url(wsUrl)
                        .header("X-ARIX-Call-Ticket", ticket).build()
                    callHttp.newWebSocket(wsRequest, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            socket = webSocket
                            joined = true
                            busy = false
                            room = roomCode
                            val audio = ArixAudioEngine(context.applicationContext, ::sendSignal) { message -> state = message }
                            if (audio.start(videoMode)) {
                                engine = audio
                                state = "Microphone ready • waiting for peer."
                            } else {
                                state = "Signaling joined, but microphone setup failed. End the call and check microphone permission."
                            }
                        }
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val packet = runCatching { JSONObject(text) }.getOrNull() ?: return
                            when (packet.optString("type")) {
                                "joined" -> {
                                    joined = true
                                    if (packet.optInt("peers") >= 2) {
                                        peerPresent = true
                                        state = "Peer present • preparing audio."
                                    } else state = "Room ready • share the code with the other user."
                                }
                                "peer_joined" -> {
                                    peerPresent = true
                                    state = "Peer joined • creating audio offer."
                                    engine?.createOffer()
                                }
                                "offer" -> {
                                    peerPresent = true
                                    state = "Incoming audio offer • negotiating."
                                    engine?.acceptOffer(packet.optString("sdp"))
                                }
                                "answer" -> engine?.acceptAnswer(packet.optString("sdp"))
                                "ice" -> engine?.addRemoteIce(packet)
                                "peer_left" -> {
                                    peerPresent = false
                                    state = "Other participant left."
                                }
                                "hangup" -> {
                                    peerPresent = false
                                    state = "Other participant ended the call."
                                    engine?.release()
                                    engine = null
                                }
                                "error" -> state = packet.optString("message", "Signaling error")
                            }
                        }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            busy = false
                            joined = false
                            engine?.release()
                            engine = null
                            state = "Signaling failed: " + (t.message ?: "network error")
                        }
                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            joined = false
                            peerPresent = false
                            engine?.release()
                            engine = null
                            state = "Call signaling closed."
                        }
                    })
                    response
                }
            }
            result.fold(
                { /* WebSocket callbacks own status; do not overwrite a fast onOpen event. */ },
                {
                    busy = false
                    room = ""
                    state = "Could not connect: " + (it.message ?: "Check server and account.")
                }
            )
        }
    }

    val mediaPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val requested = pendingRoom
        pendingRoom = ""
        val micOk = grants[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cameraOk = !videoMode || grants[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (micOk && cameraOk && requested.isNotBlank()) connect(requested)
        else state = if (!micOk) "Microphone permission is required." else "Camera permission is required for video calls."
    }
    fun requestAndConnect(code: String) {
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cameraOk = !videoMode || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (micOk && cameraOk) connect(code) else {
            pendingRoom = code
            val permissions = if (videoMode) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else arrayOf(Manifest.permission.RECORD_AUDIO)
            mediaPermission.launch(permissions)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            socket?.close(1000, "Call screen closed")
            engine?.release()
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = CallPanel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (videoMode) "ARIX INTERNET VIDEO" else "ARIX INTERNET AUDIO", color = CallGold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                Text(if (videoMode) "WebRTC video call" else "WebRTC voice call", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("Create a room and share its code, or enter a code received from another ARIX CALL user.", color = CallMuted, fontSize = 12.sp)
                if (room.isBlank()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !videoMode, onClick = { videoMode = false }, label = { Text("Audio") })
                        FilterChip(selected = videoMode, onClick = { videoMode = true }, label = { Text("Video") })
                    }
                }
                if (room.isNotBlank()) {
                    Text("ROOM CODE", color = CallMuted, fontSize = 10.sp)
                    Text(room, color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text(if (peerPresent) "Participant connected" else if (joined) "Waiting for participant" else "Connecting...", color = CallGold, fontSize = 12.sp)
                    if (videoMode) {
                        engine?.remoteRenderer?.let { renderer -> AndroidView(factory = { renderer }, modifier = Modifier.fillMaxWidth().height(230.dp)) }
                        engine?.localRenderer?.let { renderer -> AndroidView(factory = { renderer }, modifier = Modifier.fillMaxWidth().height(110.dp)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = {
                            muted = !muted
                            engine?.setMuted(muted)
                        }, modifier = Modifier.weight(1f)) { Text(if (muted) "Unmute" else "Mute") }
                        OutlinedButton(onClick = {
                            speaker = !speaker
                            engine?.setSpeaker(speaker)
                        }, modifier = Modifier.weight(1f)) { Text(if (speaker) "Earpiece" else "Speaker") }
                    }
                    if (videoMode) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { cameraOn = !cameraOn; engine?.setCameraEnabled(cameraOn) }, modifier = Modifier.weight(1f)) { Text(if (cameraOn) "Camera off" else "Camera on") }
                            OutlinedButton(onClick = { engine?.switchCamera() }, modifier = Modifier.weight(1f)) { Text("Switch camera") }
                        }
                    }
                    Button(onClick = { stopCall() }, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C3030))) { Text("End call") }
                } else {
                    Button(onClick = {
                        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
                        val random = java.security.SecureRandom()
                        val code = buildString { repeat(10) { append(chars[random.nextInt(chars.length)]) } }
                        requestAndConnect(code)
                    }, enabled = !busy && token.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = CallGold, contentColor = Color(0xFF090909))) {
                        Text(if (videoMode) "Create video call" else "Create audio call", fontWeight = FontWeight.Bold)
                    }
                    OutlinedTextField(value = joinInput, onValueChange = {
                        joinInput = it.uppercase().filter(Char::isLetterOrDigit).take(10)
                    }, label = { Text("Enter room code") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii, autoCorrect = false, imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { requestAndConnect(joinInput) },
                        enabled = !busy && token.isNotBlank() && joinInput.length == 10, modifier = Modifier.fillMaxWidth()) {
                        Text(if (videoMode) "Join video call" else "Join audio call")
                    }
                }
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CallGold)
                Text(state, color = CallMuted, fontSize = 12.sp)
            }
        }
        Text("WebRTC media uses DTLS-SRTP transport encryption. Identity-verified end-to-end encryption, TURN relay, incoming-call notifications and real-device verification are not complete yet. Video calling requires camera permission and a network path that supports media.", color = CallMuted, fontSize = 11.sp)
    }
}
