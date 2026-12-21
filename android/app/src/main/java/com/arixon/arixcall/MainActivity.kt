package com.arixon.arixcall

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Delete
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
private const val PREFS = "arix_call_local"
private const val CONTACTS_KEY = "saved_arix_ids"
private const val MESSAGES_KEY = "local_chat_messages"
private const val CONTACTS_ENCRYPTED_KEY = "saved_arix_ids_encrypted"
private const val MESSAGES_ENCRYPTED_KEY = "local_chat_messages_encrypted"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ArixCallApp() }
    }
}

private fun createRoomCode(): String {
    val random = SecureRandom()
    return buildString { repeat(10) { append(CODE_CHARS[random.nextInt(CODE_CHARS.length)]) } }
}

private fun describeNetwork(context: Context): String {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = manager.activeNetwork ?: return "Offline — no active network"
    val caps = manager.getNetworkCapabilities(network) ?: return "Network status unavailable"
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return "Connected — internet unavailable"
    val transport = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Other network"
    }
    return if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
        "Internet available • $transport"
    } else {
        "Network connected • $transport • internet not verified"
    }
}

@Composable
private fun ArixCallApp() {
    var selected by remember { mutableIntStateOf(0) }
    var roomCode by remember { mutableStateOf("") }
    var joinCode by remember { mutableStateOf("") }
    var showAddContact by remember { mutableStateOf(false) }
    var newContactId by remember { mutableStateOf("") }
    var contactError by remember { mutableStateOf("") }
    var draftMessage by remember { mutableStateOf("") }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val contacts = remember {
        val encrypted = LocalVault.decrypt(context, prefs.getString(CONTACTS_ENCRYPTED_KEY, null))
        val legacy = prefs.getStringSet(CONTACTS_KEY, emptySet()).orEmpty().sorted()
        val restored = encrypted?.let { runCatching { JSONArray(it).let { a -> (0 until a.length()).map(a::getString) } }.getOrNull() } ?: legacy
        mutableStateListOf<String>().apply { addAll(restored) }
    }
    val chatMessages = remember {
        val encrypted = LocalVault.decrypt(context, prefs.getString(MESSAGES_ENCRYPTED_KEY, null))
        val raw = encrypted ?: prefs.getString(MESSAGES_KEY, "[]")
        mutableStateListOf<String>().apply {
            runCatching {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) add(array.getString(i))
            }
        }
    }
    var micGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var networkStatus by remember { mutableStateOf(describeNetwork(context)) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraGranted = it }
    DisposableEffect(context) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { networkStatus = describeNetwork(context) }
            override fun onLost(network: Network) { networkStatus = describeNetwork(context) }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                networkStatus = describeNetwork(context)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        networkStatus = describeNetwork(context)
        onDispose { manager.unregisterNetworkCallback(callback) }
    }
    val tabs = listOf("Calls", "Chats", "Contacts", "Offline", "Your Profile")
    val icons = listOf(Icons.Default.Call, Icons.Default.Chat, Icons.Default.Contacts, Icons.Default.Bluetooth, Icons.Default.Contacts)

    fun saveContacts() {
        val array = JSONArray()
        contacts.forEach { array.put(it) }
        LocalVault.encrypt(context, array.toString())?.let { encrypted ->
            prefs.edit().putString(CONTACTS_ENCRYPTED_KEY, encrypted).remove(CONTACTS_KEY).apply()
        }
    }
    fun saveMessages() {
        val array = JSONArray()
        chatMessages.forEach { array.put(it) }
        LocalVault.encrypt(context, array.toString())?.let { encrypted ->
            prefs.edit().putString(MESSAGES_ENCRYPTED_KEY, encrypted).remove(MESSAGES_KEY).apply()
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(background = Ink, surface = Panel, primary = Gold, onBackground = Color.White, onSurface = Color.White)) {
        Scaffold(
            containerColor = Ink,
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = Gold) {
                    tabs.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = selected == index, onClick = { selected = index },
                            icon = { Icon(icons[index], contentDescription = label) }, label = { Text(label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Gold, selectedTextColor = Gold, indicatorColor = Color(0xFF332817),
                                unselectedIconColor = Muted, unselectedTextColor = Muted
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 22.dp, vertical = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(Gold, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                        Text("A", color = Ink, fontWeight = FontWeight.Black, fontSize = 24.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("ARIX CALL", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        Text("CONNECT • COMMUNICATE", color = Gold, fontSize = 9.sp, letterSpacing = 1.5.sp)
                    }
                }
                Spacer(Modifier.height(30.dp))
                Text(when (selected) { 0 -> "Start a connection."; 1 -> "Your conversations."; 2 -> "Your people."; else -> "Nearby connections." },
                    color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(when (selected) {
                    0 -> "Create an invite code or prepare your device."
                    1 -> "Local messages saved on this device."
                    2 -> "Save ARIX IDs on this device."; else -> "Find nearby ARIX CALL devices without internet."
                }, color = Muted, fontSize = 14.sp)
                Spacer(Modifier.height(22.dp))

                if (selected == 0) {
                    Surface(color = Panel, shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF383027), RoundedCornerShape(20.dp))) {
                        Column(Modifier.padding(18.dp)) {
                            Text("NEW CALL ROOM", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { roomCode = createRoomCode() }, modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)) {
                                Text("Generate invite code", fontWeight = FontWeight.Bold)
                            }
                            if (roomCode.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Text("ROOM CODE", color = Muted, fontSize = 10.sp, letterSpacing = 1.5.sp)
                                Text(roomCode, color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                                OutlinedButton(onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("ARIX CALL room code", roomCode))
                                }, modifier = Modifier.fillMaxWidth()) { Text("Copy room code") }
                            }
                            Spacer(Modifier.height(18.dp))
                            HorizontalDivider(color = Color(0xFF383027))
                            Spacer(Modifier.height(16.dp))
                            Text("JOIN A ROOM", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(value = joinCode,
                                onValueChange = { joinCode = it.uppercase().filter(Char::isLetterOrDigit).take(10) },
                                modifier = Modifier.fillMaxWidth(), label = { Text("Enter 10-character room code") },
                                singleLine = true, colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Gold, focusedLabelColor = Gold, cursorColor = Gold,
                                    unfocusedBorderColor = Color(0xFF555555)))
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { }, enabled = joinCode.length == 10, modifier = Modifier.fillMaxWidth()) {
                                Text("Join room — server setup pending")
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Surface(color = Panel, shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF383027), RoundedCornerShape(18.dp))) {
                        Column(Modifier.padding(16.dp)) {
                            Text("CONNECTION DIAGNOSTICS", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            Text(networkStatus, color = Color.White, fontSize = 13.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("This checks Android network availability only; it does not confirm ARIX signaling or call connectivity.",
                                color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider(color = Color(0xFF383027))
                            Spacer(Modifier.height(10.dp))
                            Text("DEVICE PERMISSIONS", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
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
                        }
                    }
                } else if (selected == 1) {
                    Text("DEVICE-LOCAL CHAT", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Messages stay on this phone; they are not sent to contacts.", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(chatMessages) { message ->
                            Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(message, color = Color.White, modifier = Modifier.padding(14.dp), fontSize = 14.sp)
                            }
                        }
                    }
                    OutlinedTextField(value = draftMessage, onValueChange = { draftMessage = it.take(2000) },
                        modifier = Modifier.fillMaxWidth(), label = { Text("Write a local message") }, minLines = 2, maxLines = 4,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Gold, focusedLabelColor = Gold, cursorColor = Gold))
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { chatMessages.clear(); saveMessages() }, enabled = chatMessages.isNotEmpty(),
                            modifier = Modifier.weight(1f)) { Text("Clear") }
                        Button(onClick = {
                            val message = draftMessage.trim()
                            if (message.isNotEmpty()) { chatMessages.add(message); saveMessages(); draftMessage = "" }
                        }, enabled = draftMessage.trim().isNotEmpty(), modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)) { Text("Save message") }
                    }
                } else if (selected == 2) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${contacts.size} saved ARIX ID(s)", color = Muted, fontSize = 12.sp)
                        Button(onClick = { newContactId = ""; contactError = ""; showAddContact = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)) { Text("Add contact") }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (contacts.isEmpty()) {
                        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp)) {
                                Text("No contacts saved", color = Color.White, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(5.dp))
                                Text("Add an ARIX ID to keep it on this device.", color = Muted, fontSize = 13.sp)
                            }
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(contacts, key = { it }) { id ->
                                Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(start = 15.dp, end = 5.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(38.dp).background(Color(0xFF332817), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                            Text("A", color = Gold, fontWeight = FontWeight.Bold)
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Text(id, color = Color.White, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                        IconButton(onClick = { contacts.remove(id); saveContacts() }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete contact", tint = Muted)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (selected == 3) {
                    OfflineServerScreen()
                } else {
                    YourProfileScreen()
                }
                Spacer(Modifier.weight(1f))
                Text("ARIXON • BUILDING CONNECTIONS", color = Color(0xFF666666), fontSize = 10.sp, letterSpacing = 1.2.sp)
            }
        }

        if (showAddContact) {
            AlertDialog(
                onDismissRequest = { showAddContact = false }, containerColor = Panel,
                title = { Text("Add ARIX contact", color = Color.White) },
                text = {
                    Column {
                        Text("Enter the person's ARIX ID.", color = Muted, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(value = newContactId,
                            onValueChange = { newContactId = it.trim().filter { ch -> ch.isLetterOrDigit() || ch in "._-" }.take(40); contactError = "" },
                            label = { Text("ARIX ID") }, singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Gold, focusedLabelColor = Gold, cursorColor = Gold))
                        if (contactError.isNotEmpty()) {
                            Spacer(Modifier.height(5.dp))
                            Text(contactError, color = Color(0xFFFF8A80), fontSize = 12.sp)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val id = newContactId.trim()
                        when {
                            id.length < 3 -> contactError = "ARIX ID must be at least 3 characters."
                            contacts.any { it.equals(id, ignoreCase = true) } -> contactError = "This contact is already saved."
                            else -> { contacts.add(id); contacts.sort(); saveContacts(); showAddContact = false }
                        }
                    }) { Text("Save", color = Gold) }
                },
                dismissButton = { TextButton(onClick = { showAddContact = false }) { Text("Cancel", color = Muted) } }
            )
        }
    }
}
