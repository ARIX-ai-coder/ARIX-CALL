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
import java.text.SimpleDateFormat
import java.util.Locale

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
    var customName by remember { mutableStateOf(initial?.optString("customName", "") ?: "") }
    var dob by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf("Prefer not to say") }
    var apiUrl by remember { mutableStateOf(prefs.getString("arix_api_url", "https://arix-call-signaling-c2mp.onrender.com") ?: "https://arix-call-signaling-c2mp.onrender.com") }
    var legacyArixId by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showLegacyLogin by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf(account?.optString("token", "") ?: "") }
    var signedInUid by remember { mutableStateOf(account?.optString("uid", "") ?: "") }
    var signedInName by remember { mutableStateOf(account?.optString("displayName", "") ?: "") }
    var signedInDob by remember { mutableStateOf(account?.optString("dob", "") ?: "") }
    var signedInGender by remember { mutableStateOf(account?.optString("gender", "") ?: "") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Create your ARIX CALL account.") }
    var showYourQr by remember { mutableStateOf(false) }

    fun saveAccount(accessToken: String, uid: String, name: String, birthDate: String, sex: String): Boolean {
        val encrypted = LocalVault.encrypt(context, JSONObject()
            .put("token", accessToken).put("uid", uid).put("displayName", name)
            .put("dob", birthDate).put("gender", sex).toString())
        if (encrypted != null) {
            prefs.edit().putString("arix_account_encrypted", encrypted).apply()
            token = accessToken
            signedInUid = uid
            signedInName = name
            signedInDob = birthDate
            signedInGender = sex
            customName = name
            return true
        }
        status = "Could not securely save account session."
        return false
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(color = ProfilePanel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("YOUR PROFILE", color = ProfileGold, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("ARIX identity", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(value = apiUrl, onValueChange = { apiUrl = it.trim() }, label = { Text("Render API URL (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    prefs.edit().putString("arix_api_url", apiUrl.trim().trimEnd('/')).apply()
                    busy = true; status = "Checking ARIX service..."
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { ArixApi.request(apiUrl, "/health", "GET") } }
                        busy = false
                        status = result.fold({ "Connected: ${it.optString("service", "ARIX CALL")} • ${it.optString("status", "ok")}" },
                            { "Connection failed: ${it.message ?: "Check the API URL."}" })
                    }
                }, enabled = !busy && apiUrl.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Check server connection") }

                HorizontalDivider(color = Color(0xFF383027))
                if (token.isNotBlank()) {
                    Text("ACCOUNT CONNECTED", color = ProfileGold, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.5.sp)
                    Text(signedInName, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("ARIX UID: $signedInUid", color = ProfileGold, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    OutlinedButton(onClick = { showYourQr = !showYourQr }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (showYourQr) "Hide Your QR" else "Your QR")
                    }
                    if (showYourQr) {
                        Surface(color = Color.White, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("SCAN TO CONNECT", color = Color(0xFF090909), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                ArixQrCode(uid = signedInUid, modifier = Modifier.fillMaxWidth())
                                Text("ARIX UID: $signedInUid", color = Color(0xFF090909), fontWeight = FontWeight.Bold)
                                Text("The other user can scan this code to send you a contact request.", color = Color(0xFF333333), fontSize = 11.sp)
                            }
                        }
                    }
                    if (signedInDob.isNotBlank()) Text("Date of birth: $signedInDob", color = ProfileMuted, fontSize = 12.sp)
                    if (signedInGender.isNotBlank()) Text("Gender: $signedInGender", color = ProfileMuted, fontSize = 12.sp)
                    Text("Your UID is your unique account identity. Keep it private and share it only with people you want to connect with.", color = ProfileMuted, fontSize = 12.sp)
                    OutlinedButton(onClick = {
                        prefs.edit().remove("arix_account_encrypted").apply()
                        token = ""; signedInUid = ""; signedInName = ""; signedInDob = ""; signedInGender = ""; password = ""
                        status = "Signed out on this device. New accounts currently sign in on the device where they were created."
                    }, modifier = Modifier.fillMaxWidth()) { Text("Sign out") }
                } else {
                    Text("CREATE YOUR ACCOUNT", color = ProfileGold, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.5.sp)
                    OutlinedTextField(value = customName, onValueChange = { customName = it.take(32) }, label = { Text("Full name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = dob, onValueChange = { dob = it.filter { ch -> ch.isDigit() || ch == '-' }.take(10) },
                        label = { Text("Date of birth (YYYY-MM-DD)") }, placeholder = { Text("2011-05-28") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Gender", color = ProfileMuted, fontSize = 12.sp)
                    listOf("Male", "Female", "Other", "Prefer not to say").forEach { option ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = gender == option, onClick = { gender = option }, colors = RadioButtonDefaults.colors(selectedColor = ProfileGold))
                            Text(option, color = Color.White, fontSize = 13.sp)
                        }
                    }
                    Text("Your 10-digit ARIX UID will be generated automatically after registration.", color = ProfileMuted, fontSize = 11.sp)
                    Button(onClick = {
                        val validDate = runCatching {
                            val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
                            parser.parse(dob) != null && dob.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))
                        }.getOrDefault(false)
                        if (customName.trim().length < 2) { status = "Enter your name (at least 2 characters)." }
                        else if (!validDate) { status = "Enter a valid date in YYYY-MM-DD format." }
                        else {
                            busy = true; status = "Creating your account and generating UID..."
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { ArixApi.request(apiUrl, "/auth/register", "POST",
                                        JSONObject().put("display_name", customName.trim()).put("dob", dob).put("gender", gender)) }
                                }
                                busy = false
                                result.fold({ response ->
                                    val user = response.optJSONObject("user") ?: JSONObject()
                                    val saved = saveAccount(response.optString("access_token"), user.optString("uid"),
                                        user.optString("display_name"), user.optString("dob"), user.optString("gender"))
                                    if (saved) status = "Account created successfully. Your ARIX UID is ${user.optString("uid")}."
                                }, { status = "Registration failed: ${it.message ?: "Please check your details."}" })
                            }
                        }
                    }, enabled = !busy && apiUrl.isNotBlank() && customName.trim().length >= 2 && dob.length == 10,
                        modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = ProfileGold, contentColor = Color(0xFF090909))) {
                        Text("Register")
                    }
                    TextButton(onClick = { showLegacyLogin = !showLegacyLogin }) {
                        Text(if (showLegacyLogin) "Hide existing-account login" else "Already have an older ARIX account? Login", color = ProfileGold)
                    }
                    if (showLegacyLogin) {
                        OutlinedTextField(value = legacyArixId, onValueChange = { legacyArixId = it.filter { ch -> ch.isLetterOrDigit() || ch in "._-" }.take(40) },
                            label = { Text("Old ARIX ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = password, onValueChange = { password = it.take(128) }, label = { Text("Old account password") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = {
                            busy = true; status = "Signing in to your older account..."
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { runCatching { ArixApi.request(apiUrl, "/auth/login", "POST",
                                    JSONObject().put("arix_id", legacyArixId.trim()).put("password", password)) } }
                                busy = false
                                result.fold({ response ->
                                    val user = response.optJSONObject("user") ?: JSONObject()
                                    val saved = saveAccount(response.optString("access_token"), user.optString("uid"),
                                        user.optString("display_name"), user.optString("dob"), user.optString("gender"))
                                    password = ""
                                    if (saved) status = "Signed in to your existing account."
                                }, { status = "Login failed: ${it.message ?: "Please check details."}" })
                            }
                        }, enabled = !busy && legacyArixId.trim().length >= 3 && password.length >= 10, modifier = Modifier.fillMaxWidth()) {
                            Text("Login to existing account")
                        }
                    }
                }
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = ProfileGold)
                Text(status, color = Color(0xFFBBBBBB), fontSize = 12.sp)
            }
        }
        Text("Registration asks only for your name, date of birth and gender. Your UID is generated by the server. Existing account login remains available separately.", color = ProfileMuted, fontSize = 11.sp)
    }
}
