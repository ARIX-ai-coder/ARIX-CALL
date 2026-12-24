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

private data class ArixGroupSummary(val id:String,val name:String,val members:Int,val role:String)
private data class ArixGroupMessage(val id:String,val senderUid:String,val senderName:String,val text:String,val time:Long)
private val GroupGold=Color(0xFFD8AE55)
private val GroupPanel=Color(0xFF171717)
private val GroupMuted=Color(0xFF999999)

@Composable
internal fun GroupChatScreen(modifier:Modifier=Modifier) {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("arix_call_local",Context.MODE_PRIVATE) }
    val account=remember { runCatching { JSONObject(LocalVault.decrypt(context,prefs.getString("arix_account_encrypted",null)) ?: "{}") }.getOrNull() }
    val token=account?.optString("token","").orEmpty()
    val ownUid=account?.optString("uid","").orEmpty()
    val api=prefs.getString("arix_api_url","").orEmpty()
    val scope=rememberCoroutineScope()
    val handler=remember { Handler(Looper.getMainLooper()) }
    val client=remember { OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(0,TimeUnit.MILLISECONDS).build() }
    var groups by remember { mutableStateOf(listOf<ArixGroupSummary>()) }
    var selected by remember { mutableStateOf<ArixGroupSummary?>(null) }
    var messages=remember { mutableStateListOf<ArixGroupMessage>() }
    var draft by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Create a group or open one you're a member of.") }
    var busy by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var groupName by remember { mutableStateOf("") }
    var memberUids by remember { mutableStateOf("") }
    var showAddMember by remember { mutableStateOf(false) }
    var addUid by remember { mutableStateOf("") }
    var showRename by remember { mutableStateOf(false) }
    var renameName by remember { mutableStateOf("") }
    var showMembers by remember { mutableStateOf(false) }
    var groupMembers by remember { mutableStateOf(listOf<JSONObject>()) }
    var transferTarget by remember { mutableStateOf<String?>(null) }
    var socket by remember { mutableStateOf<WebSocket?>(null) }

    fun refreshGroups() {
        if(token.isBlank() || !api.startsWith("https://")) return
        scope.launch {
            val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups","GET",token=token) } }
            result.fold({ payload ->
                val array=payload.optJSONArray("groups") ?: JSONArray()
                groups=(0 until array.length()).mapNotNull { i ->
                    array.optJSONObject(i)?.let { ArixGroupSummary(it.optString("id"),it.optString("name"),it.optInt("member_count"),it.optString("role")) }
                }
                status=if(groups.isEmpty()) "No groups yet. Create one with accepted ARIX contacts." else "Your groups"
            },{ status="Could not load groups: ${it.message}" })
        }
    }

    fun refreshGroupMessages(groupId:String) {
        scope.launch {
            val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups/$groupId/messages?limit=200","GET",token=token) } }
            result.fold({ payload ->
                val array=payload.optJSONArray("messages") ?: JSONArray()
                val latest=(0 until array.length()).mapNotNull { i ->
                    array.optJSONObject(i)?.let { ArixGroupMessage(it.optString("id"),it.optString("sender_uid"),it.optString("sender_name"),it.optString("text"),it.optLong("created_at")) }
                }
                messages.clear()
                messages.addAll(latest)
                status="History synced • ${latest.size} messages"
            },{ status="Could not sync history: ${it.message}" })
        }
    }

    fun loadGroupMembers(groupId:String) {
        scope.launch {
            val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups/$groupId/members","GET",token=token) } }
            result.fold({ payload ->
                val array=payload.optJSONArray("members") ?: JSONArray()
                groupMembers=(0 until array.length()).mapNotNull { array.optJSONObject(it) }
                showMembers=true
            },{ status="Could not load members: ${it.message}" })
        }
    }

    fun openGroup(group:ArixGroupSummary) {
        selected=group
        messages.clear()
        status="Loading group messages..."
        scope.launch {
            val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups/${group.id}/messages","GET",token=token) } }
            result.fold({ payload ->
                val array=payload.optJSONArray("messages") ?: JSONArray()
                for(i in 0 until array.length()) {
                    val item=array.optJSONObject(i) ?: continue
                    messages.add(ArixGroupMessage(item.optString("id"),item.optString("sender_uid"),item.optString("sender_name"),item.optString("text"),item.optLong("created_at")))
                }
                status="Group history loaded • connecting..."
            },{ status="Could not load messages: ${it.message}" })
        }
    }

    LaunchedEffect(token,api) { refreshGroups() }

    DisposableEffect(selected?.id,token,api) {
        val group=selected
        if(group!=null && token.isNotBlank() && api.startsWith("https://")) {
            val wsBase=api.trimEnd('/').replaceFirst("https://","wss://")
            val request=Request.Builder().url("$wsBase/ws/group/${group.id}").header("Authorization","Bearer $token").build()
            val ws=client.newWebSocket(request,object:WebSocketListener() {
                override fun onOpen(webSocket:WebSocket,response:Response) { handler.post { status="Connected • live group chat" } }
                override fun onMessage(webSocket:WebSocket,text:String) {
                    runCatching {
                        val p=JSONObject(text)
                        if(p.optString("type")=="message") {
                            val item=ArixGroupMessage(p.optString("id"),p.optString("sender_uid"),p.optString("sender_name"),p.optString("text"),p.optLong("created_at"))
                            handler.post { if(messages.none { it.id==item.id }) messages.add(item) }
                        }
                    }
                }
                override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { handler.post { status="Group connection failed: ${t.message}" } }
                override fun onClosed(webSocket:WebSocket,code:Int,reason:String) { handler.post { status="Group disconnected." } }
            })
            socket=ws
            onDispose { ws.close(1000,"group screen closed"); if(socket===ws) socket=null }
        } else {
            socket=null
            onDispose { }
        }
    }

    Column(modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        if(token.isBlank()) {
            Text("Sign in from Your Profile to use group chat.",color=Color.White)
        } else if(selected==null) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ARIX GROUPS",color=GroupGold,fontSize=12.sp,fontWeight=FontWeight.Bold,letterSpacing=1.5.sp)
                    Text(status,color=GroupMuted,fontSize=11.sp)
                }
                Button(onClick={showCreate=true},colors=ButtonDefaults.buttonColors(containerColor=GroupGold,contentColor=Color(0xFF090909))) { Text("Create group") }
                TextButton(onClick={ refreshGroups() }) { Text("Refresh",color=GroupGold) }
            }
            if(groups.isEmpty()) {
                Surface(color=GroupPanel,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text("No group conversations",color=Color.White,fontWeight=FontWeight.Bold)
                        Text("Create a group and add people whose contact requests have already been accepted.",color=GroupMuted,fontSize=12.sp)
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(groups,key={it.id}) { group ->
                        Surface(color=GroupPanel,shape=RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {                                    Text(group.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=16.sp)
                                    Text("${group.members} members • ${group.role}",color=GroupMuted,fontSize=11.sp)
                                }
                                TextButton(onClick={openGroup(group)}) { Text("Open",color=GroupGold) }
                            }
                        }
                    }
                }
            }
        } else {
            val group=selected!!
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(group.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text("${group.members} members • ${group.role} • $status",color=GroupMuted,fontSize=10.sp)
                }
                TextButton(onClick={refreshGroupMessages(group.id)}) { Text("Sync",color=GroupGold) }
                TextButton(onClick={loadGroupMembers(group.id)}) { Text("Members",color=GroupGold) }
                if(group.role=="admin") {
                    TextButton(onClick={renameName=group.name;showRename=true}) { Text("Rename",color=GroupGold) }
                    TextButton(onClick={showAddMember=true}) { Text("Add",color=GroupGold) }
                }
                TextButton(onClick={selected=null;messages.clear();refreshGroups()}) { Text("Back",color=GroupGold) }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                items(messages,key={it.id}) { item ->
                    val mine=item.senderUid==ownUid
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=if(mine) Arrangement.End else Arrangement.Start) {
                        Surface(color=if(mine) Color(0xFF3A2D18) else GroupPanel,shape=RoundedCornerShape(14.dp),modifier=Modifier.widthIn(max=290.dp)) {
                            Column(Modifier.padding(horizontal=13.dp,vertical=10.dp)) {
                                if(!mine) Text(item.senderName+" • "+item.senderUid,color=GroupGold,fontSize=10.sp,fontWeight=FontWeight.Bold)
                                Text(item.text,color=Color.White,fontSize=14.sp)
                                Text(if(mine) "Sent" else "Received",color=GroupMuted,fontSize=9.sp)
                            }
                        }
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value=draft,onValueChange={draft=it.take(4000)},modifier=Modifier.weight(1f),placeholder={Text("Message...")},maxLines=4)
                Button(onClick={
                    val value=draft.trim()
                    if(value.isNotEmpty() && socket?.send(JSONObject().put("text",value).toString())==true) draft=""
                    else status="Not connected. Reopen the group."
                },enabled=draft.isNotBlank()&&socket!=null,colors=ButtonDefaults.buttonColors(containerColor=GroupGold,contentColor=Color(0xFF090909))) { Text("Send") }
            }
        }
    }

    if(showCreate) {
        AlertDialog(onDismissRequest={showCreate=false},containerColor=GroupPanel,
            title={Text("Create ARIX group",color=Color.White)},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value=groupName,onValueChange={groupName=it.take(50)},label={Text("Group name")},singleLine=true)
                    OutlinedTextField(value=memberUids,onValueChange={memberUids=it.filter { ch -> ch.isDigit() || ch==',' || ch==' ' }.take(550)},label={Text("Member UIDs (comma separated)")},placeholder={Text("10-digit UID, 10-digit UID")},minLines=2)
                    Text("Only accepted contacts can be added. You become the group admin.",color=GroupMuted,fontSize=11.sp)
                }
            },
            confirmButton={TextButton(enabled=!busy&&groupName.isNotBlank(),onClick={
                busy=true
                val uids=memberUids.split(",").map{it.trim()}.filter{it.isNotBlank()}
                scope.launch {
                    val body=JSONObject().put("name",groupName.trim()).put("member_uids",JSONArray(uids))
                    val result=withContext(Dispatchers.IO){runCatching{ArixApi.request(api,"/groups","POST",body,token)}}
                    busy=false
                    result.fold({response->
                        showCreate=false;groupName="";memberUids=""
                        refreshGroups()
                        val created=ArixGroupSummary(response.optString("group_id"),response.optString("name"),response.optInt("member_count"),"admin")
                        openGroup(created)
                    },{status="Create failed: ${it.message}"})
                }
            }){Text("Create",color=GroupGold)}},
            dismissButton={TextButton(onClick={showCreate=false}){Text("Cancel",color=GroupMuted)}}
        )
    }

    if(showAddMember && selected!=null) {
        AlertDialog(onDismissRequest={showAddMember=false},containerColor=GroupPanel,
            title={Text("Add group member",color=Color.White)},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(value=addUid,onValueChange={addUid=it.filter(Char::isDigit).take(10)},label={Text("10-digit ARIX UID")},singleLine=true)
                Text("Only the admin can add members. The person must already be an accepted contact.",color=GroupMuted,fontSize=11.sp)
            }},
            confirmButton={TextButton(enabled=!busy&&addUid.length==10,onClick={
                busy=true
                scope.launch {
                    val result=withContext(Dispatchers.IO){runCatching{ArixApi.request(api,"/groups/${selected!!.id}/members","POST",JSONObject().put("uid",addUid),token)}}
                    busy=false
                    result.fold({showAddMember=false;addUid="";status="Member added.";refreshGroups();selected=selected?.copy(members=selected!!.members+1)},
                        {status="Could not add member: ${it.message}"})
                }
            }){Text("Add",color=GroupGold)}},
            dismissButton={TextButton(onClick={showAddMember=false}){Text("Cancel",color=GroupMuted)}}
        )
    }

    if(showMembers && selected!=null) {
        val groupId=selected!!.id
        AlertDialog(onDismissRequest={showMembers=false},containerColor=GroupPanel,
            title={Text("Group members",color=Color.White)},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.heightIn(max=360.dp)) {
                    groupMembers.forEach { member ->
                        val uid=member.optString("uid")
                        val isAdmin=member.optString("role")=="admin"
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(member.optString("display_name"),color=Color.White,fontWeight=FontWeight.SemiBold)
                                Text("$uid • ${member.optString("role")}",color=GroupMuted,fontSize=10.sp)
                            }
                            if(selected!!.role=="admin" && !isAdmin) {
                                TextButton(onClick={ transferTarget=uid }) { Text("Make admin",color=GroupGold) }
                                TextButton(onClick={
                                    scope.launch {
                                        val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups/$groupId/members/$uid","DELETE",token=token) } }
                                        result.fold({
                                            groupMembers=groupMembers.filterNot { it.optString("uid")==uid }
                                            selected=selected?.copy(members=(selected?.members ?: 1)-1)
                                            status="Member removed."
                                            refreshGroups()
                                        },{ status="Remove failed: ${it.message}" })
                                    }
                                }) { Text("Remove",color=Color(0xFFFF7777)) }
                            }
                        }
                    }
                }
            },
            confirmButton={TextButton(onClick={showMembers=false}){Text("Done",color=GroupGold)}},
            dismissButton={
                if(selected!!.role!="admin") TextButton(onClick={
                    scope.launch {
                        val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups/$groupId/members/$ownUid","DELETE",token=token) } }
                        result.fold({
                            showMembers=false;selected=null;messages.clear();status="You left the group.";refreshGroups()
                        },{ status="Could not leave group: ${it.message}" })
                    }
                }) { Text("Leave group",color=Color(0xFFFF7777)) }
            }
        )
    }

    if(transferTarget!=null && selected!=null) {
        AlertDialog(onDismissRequest={transferTarget=null},containerColor=GroupPanel,
            title={Text("Transfer group admin?",color=Color.White)},
            text={Text("This member will become the admin. You will become a regular member and can then leave the group.",color=GroupMuted)},
            confirmButton={TextButton(onClick={
                val uid=transferTarget!!
                val groupId=selected!!.id
                scope.launch {
                    val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/groups/$groupId/admin","POST",JSONObject().put("uid",uid),token) } }
                    result.fold({
                        groupMembers=groupMembers.map { member ->
                            when(member.optString("uid")) {
                                uid -> JSONObject(member.toString()).put("role","admin")
                                ownUid -> JSONObject(member.toString()).put("role","member")
                                else -> member
                            }
                        }
                        selected=selected?.copy(role="member")
                        groups=groups.map { if(it.id==groupId) it.copy(role="member") else it }
                        transferTarget=null
                        status="Admin rights transferred. You can now leave."
                    },{ status="Transfer failed: ${it.message}" })
                }
            }) { Text("Transfer",color=GroupGold) }},
            dismissButton={TextButton(onClick={transferTarget=null}){Text("Cancel",color=GroupMuted)}}
        )
    }

    if(showRename && selected!=null) {
        AlertDialog(onDismissRequest={showRename=false},containerColor=GroupPanel,
            title={Text("Rename group",color=Color.White)},
            text={OutlinedTextField(value=renameName,onValueChange={renameName=it.take(50)},label={Text("New group name")},singleLine=true)},
            confirmButton={TextButton(enabled=!busy&&renameName.isNotBlank(),onClick={
                busy=true
                val groupId=selected!!.id
                scope.launch {
                    val result=withContext(Dispatchers.IO){runCatching{ArixApi.request(api,"/groups/$groupId","PATCH",JSONObject().put("name",renameName.trim()),token)}}
                    busy=false
                    result.fold({response->
                        val newName=response.optString("name",renameName.trim())
                        selected=selected?.copy(name=newName)
                        groups=groups.map{if(it.id==groupId) it.copy(name=newName) else it}
                        status="Group renamed."
                        showRename=false
                    },{status="Rename failed: ${it.message}"})
                }
            }){Text("Save",color=GroupGold)}},
            dismissButton={TextButton(onClick={showRename=false}){Text("Cancel",color=GroupMuted)}}
        )
    }

}