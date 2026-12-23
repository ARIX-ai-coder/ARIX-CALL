package com.arixon.arixcall

import android.content.Context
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class ContactEntry(val requestId:String,val uid:String,val name:String)

@Composable
internal fun ContactsScreen(modifier:Modifier=Modifier) {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("arix_call_local",Context.MODE_PRIVATE) }
    val account=remember { runCatching { JSONObject(LocalVault.decrypt(context,prefs.getString("arix_account_encrypted",null)) ?: "{}") }.getOrNull() }
    val token=account?.optString("token","").orEmpty()
    val api=prefs.getString("arix_api_url","").orEmpty()
    val scope=rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<ContactEntry?>(null) }
    var status by remember { mutableStateOf("Search a 10-digit UID to find a user.") }
    var busy by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf(listOf<ContactEntry>()) }
    var incoming by remember { mutableStateOf(listOf<ContactEntry>()) }
    var outgoing by remember { mutableStateOf(listOf<ContactEntry>()) }

    fun refresh() {
        if(token.isBlank() || !api.startsWith("https://")) return
        scope.launch {
            val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/contacts","GET",token=token) } }
            result.onSuccess { payload ->
                fun parse(key:String):List<ContactEntry> {
                    val array=payload.optJSONArray(key) ?: return emptyList()
                    return (0 until array.length()).mapNotNull { i ->
                        array.optJSONObject(i)?.let { ContactEntry(it.optString("id"),it.optString("uid"),it.optString("display_name")) }
                    }
                }
                accepted=parse("accepted"); incoming=parse("incoming"); outgoing=parse("outgoing")
            }.onFailure { status="Could not load contacts: ${it.message}" }
        }
    }
    LaunchedEffect(token,api) { refresh() }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        if(token.isBlank()) {
            Text("Sign in from Your Profile to search and add contacts.",color=Color.White)
        } else {
            Text("ADD CONTACT BY UID",color=Color(0xFFD8AE55),fontWeight=FontWeight.Bold,fontSize=12.sp,letterSpacing=1.4.sp)
            OutlinedTextField(value=query,onValueChange={query=it.filter(Char::isDigit).take(10);found=null},
                modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Enter 10-digit UID")})
            Button(onClick={
                busy=true; status="Searching..."; found=null
                scope.launch {
                    val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/users/search/$query","GET",token=token) } }
                    busy=false
                    result.fold({ payload ->
                        val u=payload.optJSONObject("user") ?: JSONObject()
                        found=ContactEntry("",u.optString("uid"),u.optString("display_name"))
                        status="User found."
                    },{ status=it.message ?: "User not found." })
                }
            },enabled=!busy && query.length==10,modifier=Modifier.fillMaxWidth(),
                colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFD8AE55),contentColor=Color(0xFF090909))) { Text("Search UID") }
            found?.let { person ->
                Surface(color=Color(0xFF171717),shape=RoundedCornerShape(15.dp),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text(person.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=18.sp)
                        Text("UID: ${person.uid}",color=Color(0xFFD8AE55),fontSize=13.sp)
                        Button(onClick={
                            busy=true
                            scope.launch {
                                val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/contacts/request","POST",JSONObject().put("uid",person.uid),token) } }
                                busy=false
                                status=result.fold({"Request sent. Waiting for acceptance."},{it.message ?: "Request failed."})
                                found=null; refresh()
                            }
                        },enabled=!busy,modifier=Modifier.fillMaxWidth()) { Text("Send Contact Request") }
                    }
                }
            }
            Text(status,color=Color(0xFFBBBBBB),fontSize=12.sp)
            HorizontalDivider(color=Color(0xFF393027))
            Text("REQUESTS RECEIVED (${incoming.size})",color=Color(0xFFD8AE55),fontWeight=FontWeight.Bold,fontSize=12.sp)
            if(incoming.isEmpty()) Text("No pending requests.",color=Color(0xFF999999),fontSize=12.sp)
            incoming.forEach { person ->
                Surface(color=Color(0xFF171717),shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(person.name,color=Color.White,fontWeight=FontWeight.SemiBold)
                        Text("UID: ${person.uid}",color=Color(0xFF999999),fontSize=11.sp)
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick={
                                scope.launch {
                                    val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/contacts/accept","POST",JSONObject().put("request_id",person.requestId),token) } }
                                    status=result.fold({"Request accepted."},{it.message ?: "Accept failed."});refresh()
                                }
                            },modifier=Modifier.weight(1f)) { Text("Accept") }
                            OutlinedButton(onClick={
                                scope.launch {
                                    val result=withContext(Dispatchers.IO) { runCatching { ArixApi.request(api,"/contacts/reject","POST",JSONObject().put("request_id",person.requestId),token) } }
                                    status=result.fold({"Request rejected."},{it.message ?: "Reject failed."});refresh()
                                }
                            },modifier=Modifier.weight(1f)) { Text("Reject") }
                        }
                    }
                }
            }
            HorizontalDivider(color=Color(0xFF393027))
            Text("MY CONTACTS (${accepted.size})",color=Color(0xFFD8AE55),fontWeight=FontWeight.Bold,fontSize=12.sp)
            if(accepted.isEmpty()) Text("Accepted contacts will appear here.",color=Color(0xFF999999),fontSize=12.sp)
            accepted.forEach { person ->
                Text("${person.name} • UID: ${person.uid}",color=Color.White,fontSize=13.sp)
            }
            Text("OUTGOING REQUESTS (${outgoing.size})",color=Color(0xFFD8AE55),fontWeight=FontWeight.Bold,fontSize=12.sp)
            outgoing.forEach { person ->
                Text("${person.name} • UID: ${person.uid} — Pending",color=Color(0xFFBBBBBB),fontSize=12.sp)
            }
            if(busy) LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=Color(0xFFD8AE55))
        }
    }
}
