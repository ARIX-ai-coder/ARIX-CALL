package com.arixon.arixcall

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.security.SecureRandom

private val Ink = Color(0xFF090909)
private val Panel = Color(0xFF171717)
private val Gold = Color(0xFFD8AE55)
private val Muted = Color(0xFF999999)
private const val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ArixCallApp() }
    }
}

private fun createRoomCode(): String {
    val random = SecureRandom()
    return buildString {
        repeat(10) { append(CODE_CHARS[random.nextInt(CODE_CHARS.length)]) }
    }
}

@Composable
private fun ArixCallApp() {
    var selected by remember { mutableIntStateOf(0) }
    var roomCode by remember { mutableStateOf("") }
    var joinCode by remember { mutableStateOf("") }
    val context = LocalContext.current
    var micGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        micGranted = it
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
    }
    val tabs = listOf("Calls", "Chats", "Contacts")
    val icons = listOf(Icons.Default.Call, Icons.Default.Chat, Icons.Default.Contacts)

    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Gold,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(
            containerColor = Ink,
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = Gold) {
                    tabs.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = selected == index,
                            onClick = { selected = index },
                            icon = { Icon(icons[index], contentDescription = label) },
                            label = { Text(label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Gold,
                                selectedTextColor = Gold,
                                indicatorColor = Color(0xFF332817),
                                unselectedIconColor = Muted,
                                unselectedTextColor = Muted
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 22.dp, vertical = 18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(42.dp).background(Gold, RoundedCornerShape(13.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("A", color = Ink, fontWeight = FontWeight.Black, fontSize = 24.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("ARIX CALL", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        Text("CONNECT • COMMUNICATE", color = Gold, fontSize = 9.sp, letterSpacing = 1.5.sp)
                    }
                }
                Spacer(Modifier.height(30.dp))
                Text(
                    when (selected) { 0 -> "Start a connection."; 1 -> "Your conversations."; else -> "People" },
                    color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when (selected) {
                        0 -> "Create an invite code or prepare your device."
                        1 -> "Your messages will appear here when chat is connected."
                        else -> "Your saved contacts will appear here."
                    },
                    color = Muted, fontSize = 14.sp
                )
                Spacer(Modifier.height(22.dp))
                if (selected == 0) {
                    Surface(
                        color = Panel,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF383027), RoundedCornerShape(20.dp))
                    ) {
                        Column(Modifier.padding(18.dp)) {
                            Text("NEW CALL ROOM", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { roomCode = createRoomCode() },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)
                            ) { Text("Generate invite code", fontWeight = FontWeight.Bold) }
                            if (roomCode.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Text("ROOM CODE", color = Muted, fontSize = 10.sp, letterSpacing = 1.5.sp)
                                Text(roomCode, color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                                OutlinedButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("ARIX CALL room code", roomCode))
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Copy room code") }
                            }
                            Spacer(Modifier.height(18.dp))
                            HorizontalDivider(color = Color(0xFF383027))
                            Spacer(Modifier.height(16.dp))
                            Text("JOIN A ROOM", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = joinCode,
                                onValueChange = { joinCode = it.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(10) },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Enter 10-character room code") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Gold, focusedLabelColor = Gold,
                                    cursorColor = Gold, unfocusedBorderColor = Color(0xFF555555)
                                )
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { },
                                enabled = joinCode.length == 10,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Join room — server setup pending") }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        color = Panel,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF383027), RoundedCornerShape(18.dp))
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("DEVICE PERMISSIONS", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.weight(1f)) {
                                    Text("Microphone", color = Color.White, fontWeight = FontWeight.SemiBold)
                                    Text(if (micGranted) "Permission granted" else "Permission not granted", color = Muted, fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = { if (!micGranted) micPermission.launch(Manifest.permission.RECORD_AUDIO) }) {
                                    Text(if (micGranted) "Allowed" else "Enable")
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.weight(1f)) {
                                    Text("Camera", color = Color.White, fontWeight = FontWeight.SemiBold)
                                    Text(if (cameraGranted) "Permission granted" else "Permission not granted", color = Muted, fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = { if (!cameraGranted) cameraPermission.launch(Manifest.permission.CAMERA) }) {
                                    Text(if (cameraGranted) "Allowed" else "Enable")
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text("Permissions only allow future media access. Audio/video calling is not connected in this build.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                        }
                    }
                } else {
                    Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (selected == 1) "Chat service is not connected yet." else "Contact management is coming in a future build.",
                            color = Muted, modifier = Modifier.padding(20.dp), fontSize = 14.sp
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Text("ARIXON • BUILDING CONNECTIONS", color = Color(0xFF666666), fontSize = 10.sp, letterSpacing = 1.2.sp)
            }
        }
    }
}
