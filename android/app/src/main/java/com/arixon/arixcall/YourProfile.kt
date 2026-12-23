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

private val ProfileGold = Color(0xFFD8AE55)
private val ProfilePanel = Color(0xFF171717)
private val ProfileMuted = Color(0xFF999999)

@Composable
internal fun YourProfileScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("arix_call_local", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val stored = remember { LocalVault.decrypt(context, prefs.getString("user_profile_encrypted", null)) }
    val initial = remember { runCatching { JSONObject(stored ?: "{}") }.getOrNull() }
    val accountData = remember { LocalVault.decrypt(context, prefs.getString("arix_account_encrypted", null)) }
    val account = remember { runCatching { JSONObject(accountData ?: "{}") }.getOrNull() }
    var arixId by remember { mutableStateOf(initial?.optString("arixId", "") ?: "") }
    var customName by remember { mutableStateOf(initial?.optString("customName", "") ?: "") }
    var apiUrl by remember { mutableStateOf(prefs.getString("arix_api_url", "https://arix-call-signaling-c2mp.onrender.com") ?: "https://arix-call-signaling-c2mp.onrender.com") }
    var password by remember { mutableStateOf("") }
    var token by remember { mutableStateOf(account?.optString("token", "") ?: "") }
    var signedInId by remember { mutableStateOf(account?.optString("arixId", "") ?: "") }
    var signedInUid by remember { mutableStateOf(account?.optString("uid", "") ?: "") }
    var signedInName by remember { mutableStateOf(account?.optString("displayName", "") ?: "") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Connect to the ARIX CALL account service.") }

    fun saveAccount(accessToken: String, id: String, uid: String, name: String): Boolean {
        val encrypted = LocalVault.encrypt(context, JSONObject()
            .put("token", accessToken).put("arixId", id).put("uid", uid).put("displayName", name).toString())
        if (encrypted != null) {
            prefs.edit().putString("arix_account_encrypted", encrypted).apply()
            token = accessToken
            signedInId = id
            signedInUid = uid
            signedInName = name
            arixId = id
            customName = name
            return true
        } else {
            status = "Could not securely save account session."
            return false
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(color = ProfilePanel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("YOUR PROFILE", color = ProfileGold, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("ARIX identity", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(value = apiUrl, onValueChange = { apiUrl = it.trim() }, label = { Text("Render API URL (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    prefs.edit().putString("arix_api_url", apiUrl.trim().trimEnd('/')).apply()
                    busy = true
                    status = "Checking ARIX service..."
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { ArixApi.request(apiUrl, "/health", "GET") }
                        }
                        busy = false
                        status = result.fold(
                            { "Connected: ${it.optString("service", "ARIX CALL")} • ${it.optString("status", "ok")}" },
                            { "Connection failed: ${it.message ?: "Check the API URL."}" }
                        )
                    }
                }, enabled = !busy && apiUrl.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Check server connection") }

                HorizontalDivider(color = Color(0xFF383027))
                if (token.isNotBlank()) {
                    Text("ACCOUNT CONNECTED", color = ProfileGold, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.5.sp)
                    Text(signedInName, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("UID: $signedInUid", color = ProfileGold, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("Login ID: @$signedInId", color = ProfileMuted, fontSize = 12.sp)
                    Text("Signed-in session is encrypted at rest on this device.", color = ProfileMuted, fontSize = 12.sp)
                    OutlinedButton(onClick = {
                        prefs.edit().remove("arix_account_encrypted").apply()
                        token = ""; signedInId = ""; signedInUid = ""; signedInName = ""; password = ""
                        status = "Signed out on this device."
                    }, modifier = Modifier.fillMaxWidth()) { Text("Sign out") }
                } else {
                    Text("CREATE / SIGN IN", color = ProfileGold, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.5.sp)
                    OutlinedTextField(value = arixId, onValueChange = { arixId = it.filter { ch -> ch.isLetterOrDigit() || ch in "._-" }.take(40) }, label = { Text("ARIX ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = customName, onValueChange = { customName = it.take(32) }, label = { Text("Display name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = password, onValueChange = { password = it.take(128) }, label = { Text("Password (minimum 10 characters)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Use a unique password. This account service does not yet provide password recovery or multi-factor verification.", color = ProfileMuted, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            busy = true; status = "Creating ARIX account..."
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        ArixApi.request(apiUrl, "/auth/register", "POST",
                                            JSONObject().put("arix_id", arixId.trim()).put("display_name", customName.trim()).put("password", password))
                                    }
                                }
                                busy = false
                                result.fold({ response ->
                                    val user = response.optJSONObject("user") ?: JSONObject()
                                    val saved = saveAccount(response.optString("access_token"), user.optString("arix_id"), user.optString("uid"), user.optString("display_name"))
                                    password = ""
                                    if (saved) status = "ARIX account created and signed in."
                                }, { status = "Registration failed: ${it.message ?: "Please check details."}" })
                            }
                        }, enabled = !busy && apiUrl.isNotBlank() && arixId.trim().length >= 3 && customName.isNotBlank() && password.length >= 10,
                            modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = ProfileGold, contentColor = Color(0xFF090909))) { Text("Register") }
                        OutlinedButton(onClick = {
                            busy = true; status = "Signing in..."
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { ArixApi.request(apiUrl, "/auth/login", "POST",
                                        JSONObject().put("arix_id", arixId.trim()).put("password", password)) }
                                }
                                busy = false
                                result.fold({ response ->
                                    val user = response.optJSONObject("user") ?: JSONObject()
                                    val saved = saveAccount(response.optString("access_token"), user.optString("arix_id"), user.optString("uid"), user.optString("display_name"))
                                    password = ""
                                    if (saved) status = "Signed in to ARIX CALL."
                                }, { status = "Login failed: ${it.message ?: "Please check details."}" })
                            }
                        }, enabled = !busy && apiUrl.isNotBlank() && arixId.trim().length >= 3 && password.length >= 10,
                            modifier = Modifier.weight(1f)) { Text("Login") }
                    }
                }
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = ProfileGold)
                Text(status, color = Color(0xFFBBBBBB), fontSize = 12.sp)
            }
        }
        Text("The ARIX ID and session are now designed to use the online account API. Existing custom profile data remains stored locally. Account login does not yet mean calling or chat is connected.", color = ProfileMuted, fontSize = 11.sp)
    }
}
