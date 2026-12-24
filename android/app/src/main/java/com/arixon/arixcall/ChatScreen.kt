package com.arixon.arixcall

import android.content.Context
import android.os.Handler
import android.os.Looper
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private data class ArixChatMessage(val id:String,val sender:String,val text:String,val time:Long,val status:String="sent")
private val ChatGold=Color(0xFFD8AE55)
private val ChatPanel=Color(0xFF171717)
private val ChatMuted=Color(0xFF999999)

@Composable
internal fun ChatScreen(modifier:Modifier=Modifier) {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("arix_call_local",Context.MODE_PRIVATE) }
    val accountJson=remember { LocalVault.decrypt(context,prefs.getString("arix_account_encrypted",null)) }
    val account=remember { runCatching { JSONObject(accountJson ?: "{}") }.getOrNull() }
    val token=account?.optString("token","").orEmpty()
    val ownId=account?.optString("arixId","").orEmpty()
    val apiUrl=prefs.getString("arix_api_url","").orEmpty()
    val scope=rememberCoroutineScope()
    val handler=remember { Handler(Looper.getMainLooper()) }
    val client=remember { OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(0,TimeUnit.MILLISECONDS).build() }
    var peerInput by remember { mutableStateOf("") }
    var peerName by remember { mutableStateOf("") }
    var room by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Enter another user's 10-digit UID. Contact acceptance is required.") }
    var busy by remember { mutableStateOf(false) }
    var socket by remember { mutableStateOf<WebSocket?>(null) }
    val messages=remember { mutableStateListOf<ArixChatMessage>() }
    fun addMessage(item:ArixChatMessage) { if(messages.none { it.id==item.id }) messages.add(item) }
    var e2eeKeyStatus by remember { mutableStateOf("Device encryption keys not registered yet.") }
    var identityFingerprint by remember { mutableStateOf("") }
    var identityDeviceId by remember { mutableStateOf("") }
    var identityStatus by remember { mutableStateOf("Contact identity has not been checked.") }
    var identityCanPin by remember { mutableStateOf(false) }

    LaunchedEffect(token, apiUrl) {
        if (token.isNotBlank() && apiUrl.startsWith("https://")) {
            e2eeKeyStatus = "Registering device identity and public prekeys..."
            val result = withContext(Dispatchers.IO) {
                runCatching { ArixE2eeKeyManager.ensurePublished(context, apiUrl, token) }
            }
            e2eeKeyStatus = result.fold({ it }, { "E2EE key registration failed: " + (it.message ?: "unknown error") })
        }
    }

    LaunchedEffect(room, peerInput, token, apiUrl) {
        if (room.isNotBlank() && peerInput.length == 10 && token.isNotBlank() && apiUrl.startsWith("https://")) {
            identityStatus = "Checking contact device identity..."
            identityCanPin = false
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val response = ArixApi.request(apiUrl, "/e2ee/devices/" + peerInput, "GET", token = token)
                    val devices = response.optJSONArray("devices") ?: JSONArray()
                    require(devices.length() > 0) { "Contact has not registered an E2EE device yet." }
                    val device = devices.getJSONObject(0)
                    val deviceId = device.getString("device_id")
                    val fingerprint = ArixIdentityVerification.fingerprint(device.getString("identity_key"))
                    Triple(deviceId, fingerprint, ArixIdentityVerification.pinnedFingerprint(context, peerInput, deviceId))
                }
            }
            result.fold({ resultValue ->
                val deviceId = resultValue.first
                val fingerprint = resultValue.second
                val pinned = resultValue.third
                identityDeviceId = deviceId
                identityFingerprint = fingerprint
                identityCanPin = true
                identityStatus = when {
                    pinned == null -> "New identity. Compare this fingerprint with your contact before trusting it."
                    pinned == fingerprint -> "Verified identity: fingerprint matches your saved record."
                    else -> "WARNING: Identity key changed. Do not trust it until you verify the new fingerprint independently."
                }
            }, { error ->
                identityFingerprint = ""
                identityStatus = "Identity check unavailable: " + (error.message ?: "unknown error")
            })
        }
    }
    DisposableEffect(room,token,apiUrl) {
        if(room.isNotBlank() && token.isNotBlank() && apiUrl.startsWith("https://")) {
            val wsBase=apiUrl.trimEnd('/').replaceFirst("https://","wss://")
            val request=Request.Builder().url("$wsBase/ws/chat/$room").header("Authorization", "Bearer $token").build()
            val ws=client.newWebSocket(request,object:WebSocketListener() {
                override fun onOpen(webSocket:WebSocket,response:Response) { handler.post { status="Connected • live chat ready" } }
                override fun onMessage(webSocket:WebSocket,text:String) {
                    runCatching {
                        val packet=JSONObject(text)
                        when(packet.optString("type")) {
                            "message" -> {
                                val item=ArixChatMessage(packet.optString("id"),packet.optString("sender"),packet.optString("text"),packet.optLong("created_at"),packet.optString("status","delivered"))
                                handler.post {
                                    addMessage(item)
                                    // This chat screen is visible: acknowledge receipt/read to the sender.
                                    webSocket.send(JSONObject().put("type","ack").put("id",item.id).put("status","read").toString())
                                }
                            }
                            "delivery" -> {
                                val messageId=packet.optString("id")
                                handler.post {
                                    val index=messages.indexOfFirst { it.id==messageId }
                                    if(index>=0) messages[index]=messages[index].copy(status=packet.optString("status","delivered"))
                                }
                            }
                        }
                    }
                }
                override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) {
                    handler.post { status="Chat connection failed: ${t.message ?: "network error"}" }
                }
                override fun onClosed(webSocket:WebSocket,code:Int,reason:String) { handler.post { status="Chat disconnected." } }
            })
            socket=ws
            onDispose { ws.close(1000,"screen closed"); if(socket===ws) socket=null }
        } else { socket=null; onDispose { } }
    }

    Column(modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("REAL-TIME ARIX CHAT",color=ChatGold,fontSize=11.sp,letterSpacing=1.8.sp,fontWeight=FontWeight.Bold)
        Text(e2eeKeyStatus,color=ChatMuted,fontSize=10.sp)
        if(token.isBlank()) {
            Surface(color=ChatPanel,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Sign in required",color=Color.White,fontWeight=FontWeight.Bold)
                    Text("Open Your Profile and sign in to an ARIX account before starting a chat.",color=ChatMuted,fontSize=12.sp)
                }
            }
        } else if(room.isBlank()) {
            Text("Signed in as @$ownId",color=ChatMuted,fontSize=12.sp)
            OutlinedTextField(value=peerInput,onValueChange={peerInput=it.filter(Char::isDigit).take(10)},
                modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Recipient 10-digit UID")})
            Button(onClick={
                busy=true; status="Finding ARIX account and opening conversation..."
                scope.launch {
                    val result=withContext(Dispatchers.IO) {
                        runCatching { ArixApi.request(apiUrl,"/chats/open","POST",JSONObject().put("peer_uid",peerInput.trim()),token) }
                    }
                    busy=false
                    result.fold({ response->
                        room=response.optString("room")
                        peerName=response.optJSONObject("peer")?.optString("display_name").orEmpty()
                        status=if(room.isNotBlank()) "Conversation created." else "Server did not return a conversation."
                        if(room.isNotBlank()) {
                            val history=withContext(Dispatchers.IO) {
                                runCatching { ArixApi.request(apiUrl,"/chats/$room/messages","GET",token=token) }
                            }
                            history.onSuccess { payload->
                                val array=payload.optJSONArray("messages")?:JSONArray()
                                for(i in 0 until array.length()) {
                                    val m=array.optJSONObject(i)?:continue
                                    addMessage(ArixChatMessage(m.optString("id"),m.optString("sender"),m.optString("text"),m.optLong("created_at"),m.optString("status",if(m.optString("sender").equals(ownId,ignoreCase=true)) "sent" else "read")))
                                }
                            }.onFailure { status="Conversation opened; history unavailable: ${it.message}" }
                        }
                    },{ status="Could not open chat: ${it.message ?: "Check server and ARIX ID."}" })
                }
            },enabled=!busy&&peerInput.trim().length==10&&apiUrl.startsWith("https://"),modifier=Modifier.fillMaxWidth(),
                colors=ButtonDefaults.buttonColors(containerColor=ChatGold,contentColor=Color(0xFF090909))) {
                Text(if(busy) "Please wait..." else "Open accepted contact chat",fontWeight=FontWeight.Bold)
            }
            Text("Chat opens only after the recipient accepts your contact request.",color=ChatMuted,fontSize=11.sp)
        } else {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween,modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(peerName.ifBlank { peerInput },color=Color.White,fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text(status,color=ChatMuted,fontSize=11.sp)
                }
                TextButton(onClick={socket?.close(1000,"back");socket=null;room="";messages.clear();status="Choose a contact."}) { Text("Back",color=ChatGold) }
            }
            Surface(color=ChatPanel, shape=RoundedCornerShape(12.dp), modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text("CONTACT IDENTITY • SHA-256", color=ChatGold, fontSize=10.sp, fontWeight=FontWeight.Bold)
                    Text(identityStatus, color=if(identityStatus.startsWith("WARNING")) Color(0xFFFFB36B) else ChatMuted, fontSize=11.sp)
                    if (identityFingerprint.isNotBlank()) {
                        Text(identityFingerprint, color=Color.White, fontSize=11.sp, fontWeight=FontWeight.Medium)
                        Text("Compare the full code with your contact through a separate trusted channel. Never approve a changed key just to clear the warning.", color=ChatMuted, fontSize=10.sp)
                    }
                    if (identityCanPin && !identityStatus.startsWith("Verified identity")) {
                        TextButton(onClick={
                            runCatching { ArixIdentityVerification.pin(context, peerInput, identityDeviceId, identityFingerprint) }
                                .onSuccess { identityStatus = "Identity fingerprint saved as manually verified." }
                                .onFailure { error -> identityStatus = "Could not save verification: " + (error.message ?: "unknown error") }
                        }) { Text("I compared it and verified this identity", color=ChatGold) }
                    }
                }
            }
            LazyColumn(modifier=Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                items(messages,key={it.id}) { message->
                    val mine=message.sender.equals(ownId,ignoreCase=true)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=if(mine) Arrangement.End else Arrangement.Start) {
                        Surface(color=if(mine) Color(0xFF3A2D18) else ChatPanel,shape=RoundedCornerShape(14.dp),modifier=Modifier.widthIn(max=290.dp)) {
                            Column(Modifier.padding(horizontal=13.dp,vertical=10.dp)) {
                                if(!mine) Text("@${message.sender}",color=ChatGold,fontSize=10.sp,fontWeight=FontWeight.Bold)
                                Text(message.text,color=Color.White,fontSize=14.sp)
                                Text(if(mine) when(message.status) { "read" -> "Read"; "delivered" -> "Delivered"; else -> "Sent" } else "Received",color=ChatMuted,fontSize=9.sp)
                            }
                        }
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value=draft,onValueChange={draft=it.take(4000)},modifier=Modifier.weight(1f),placeholder={Text("Message...")},maxLines=4)
                Button(onClick={
                    val value=draft.trim()
                    if(value.isNotEmpty()) {
                        val sent=socket?.send(JSONObject().put("text",value).toString())?:false
                        if(sent) draft="" else status="Not connected. Reopen the conversation."
                    }
                },enabled=draft.isNotBlank()&&socket!=null,colors=ButtonDefaults.buttonColors(containerColor=ChatGold,contentColor=Color(0xFF090909))) { Text("Send") }
            }
            Text("Chat currently uses HTTPS/WSS transport. End-to-end encryption is not enabled yet; don't send sensitive information.",color=Color(0xFFFFC46B),fontSize=10.sp)
        }
        if(busy) LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=ChatGold)
        if(room.isBlank()) Text(status,color=ChatMuted,fontSize=11.sp)
    }
}
