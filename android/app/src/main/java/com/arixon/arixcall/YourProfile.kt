package com.arixon.arixcall

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

@Composable
internal fun YourProfileScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("arix_call_local", Context.MODE_PRIVATE) }
    val stored = remember { LocalVault.decrypt(context, prefs.getString("user_profile_encrypted", null)) }
    val initial = remember { runCatching { JSONObject(stored ?: "{}") }.getOrNull() }
    var arixId by remember { mutableStateOf(initial?.optString("arixId", "") ?: "") }
    var customName by remember { mutableStateOf(initial?.optString("customName", "") ?: "") }
    var message by remember { mutableStateOf("Your profile is saved on this device.") }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(color = Color(0xFF171717), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("YOUR PROFILE", color = Color(0xFFD8AE55), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("Set your ARIX identity", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Your custom name is your display name. ARIX ID is your chosen identifier; this does not register or verify an account.", color = Color(0xFF999999), fontSize = 12.sp)
                OutlinedTextField(value = arixId, onValueChange = { value -> arixId = value.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }.take(40) }, label = { Text("Your ARIX ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = customName, onValueChange = { customName = it.take(32) }, label = { Text("Custom name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    val id = arixId.trim()
                    val name = customName.trim()
                    if (id.length < 3 || name.isBlank()) message = "Enter an ARIX ID (at least 3 characters) and custom name."
                    else {
                        val json = JSONObject().put("arixId", id).put("customName", name).toString()
                        val encrypted = LocalVault.encrypt(context, json)
                        if (encrypted != null) {
                            prefs.edit().putString("user_profile_encrypted", encrypted).apply()
                            arixId = id
                            customName = name
                            message = "Profile saved securely on this device."
                        } else message = "Could not encrypt profile. Please try again."
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Save Profile") }
                Text(message, color = Color(0xFFBBBBBB), fontSize = 12.sp)
            }
        }
        Text("Profile storage is device-local and encrypted at rest. It is not synced to an ARIX account or other phones yet.", color = Color(0xFF999999), fontSize = 11.sp)
    }
}
