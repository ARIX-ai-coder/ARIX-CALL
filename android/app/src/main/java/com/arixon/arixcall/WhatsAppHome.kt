package com.arixon.arixcall

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ArixBg = Color(0xFF090B0A)
private val ArixSurface = Color(0xFF151916)
private val ArixGold = Color(0xFFD8AE55)
private val ArixTextMuted = Color(0xFF9AA39C)
private val ArixGreen = Color(0xFF1D6B50)

private enum class HomePage(val label: String) {
    CHATS("Chats"), UPDATES("Updates"), COMMUNITIES("Communities"), CALLS("Calls"), CONTACTS("Contacts"), SETTINGS("Settings")
}

@Composable
internal fun ArixCallWhatsAppApp() {
    val appContext = LocalContext.current
    val appPrefs = remember { appContext.getSharedPreferences("arix_call_local", android.content.Context.MODE_PRIVATE) }
    val account = remember { runCatching { org.json.JSONObject(LocalVault.decrypt(appContext, appPrefs.getString("arix_account_encrypted", null)) ?: "{}") }.getOrNull() }
    val authToken = account?.optString("token", "").orEmpty()
    val apiBase = appPrefs.getString("arix_api_url", "").orEmpty()
    LaunchedEffect(authToken, apiBase) {
        while (authToken.isNotBlank() && apiBase.startsWith("https://")) {
            withContext(Dispatchers.IO) {
                runCatching { ArixApi.request(apiBase, "/presence/heartbeat", "POST", org.json.JSONObject(), authToken) }
            }
            kotlinx.coroutines.delay(30_000)
        }
    }
    var page by remember { mutableStateOf(HomePage.CHATS) }
    var showMenu by remember { mutableStateOf(false) }
    var showStatusDialog by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    val localStatuses = remember { mutableStateListOf<String>() }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = ArixGold, secondary = ArixGreen, background = ArixBg,
        surface = ArixSurface, onPrimary = Color(0xFF101010),
        onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(
            containerColor = ArixBg,
            topBar = {
                Column(Modifier.fillMaxWidth().background(ArixSurface)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 13.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(37.dp).clip(RoundedCornerShape(12.dp)).background(ArixGold), contentAlignment = Alignment.Center) {
                            Text("A", color = ArixBg, fontWeight = FontWeight.Black, fontSize = 23.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("ARIX", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 23.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { page = HomePage.CONTACTS }) {
                            Icon(Icons.Default.Search, contentDescription = "Find ARIX UID", tint = Color.White)
                        }
                        IconButton(onClick = { page = HomePage.SETTINGS }) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color.White)
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options", tint = Color.White)
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(text = { Text("Your profile") }, onClick = { showMenu = false; page = HomePage.SETTINGS })
                                DropdownMenuItem(text = { Text("Settings") }, onClick = { showMenu = false; page = HomePage.SETTINGS })
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        HomePage.entries.filter { it != HomePage.SETTINGS && it != HomePage.CONTACTS }.forEach { item ->
                            val active = page == item
                            Column(
                                Modifier.weight(1f).clickable { page = item }.padding(top = 7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(item.label.uppercase(), color = if (active) ArixGold else ArixTextMuted,
                                    fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = .5.sp)
                                Spacer(Modifier.height(9.dp))
                                Box(Modifier.fillMaxWidth().height(3.dp).background(if (active) ArixGold else Color.Transparent))
                            }
                        }
                    }
                }
            },
            floatingActionButton = {
                when (page) {
                    HomePage.CHATS -> FloatingActionButton(onClick = { page = HomePage.CONTACTS }, containerColor = ArixGold, contentColor = ArixBg) {
                        Icon(Icons.Default.Chat, contentDescription = "New chat")
                    }
                    HomePage.UPDATES -> FloatingActionButton(onClick = { showStatusDialog = true }, containerColor = ArixGold, contentColor = ArixBg) {
                        Icon(Icons.Default.Add, contentDescription = "Add status")
                    }
                    HomePage.CALLS -> FloatingActionButton(onClick = { page = HomePage.CALLS }, containerColor = ArixGold, contentColor = ArixBg) {
                        Icon(Icons.Default.Call, contentDescription = "Start call")
                    }
                    else -> Unit
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                when (page) {
                    HomePage.CHATS -> {
                        Text("Your conversations", color = ArixTextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
                        ChatScreen(Modifier.fillMaxSize().padding(horizontal = 16.dp))
                    }
                    HomePage.UPDATES -> UpdatesPage(localStatuses, onAdd = { showStatusDialog = true })
                    HomePage.COMMUNITIES -> CommunitiesPage()
                    HomePage.CALLS -> {
                        Text("Recent calls", color = ArixTextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
                        CallScreen(Modifier.fillMaxSize().padding(horizontal = 16.dp))
                    }
                    HomePage.SETTINGS -> YourProfileScreen(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp))
                    HomePage.CONTACTS -> ContactsScreen(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp))
                }
            }
        }
        if (showStatusDialog) {
            AlertDialog(
                onDismissRequest = { showStatusDialog = false },
                containerColor = ArixSurface,
                title = { Text("Add text update", color = Color.White) },
                text = {
                    OutlinedTextField(
                        value = statusText, onValueChange = { statusText = it.take(500) },
                        label = { Text("What's on your mind?") }, modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (statusText.isNotBlank()) localStatuses.add(0, statusText.trim())
                        statusText = ""; showStatusDialog = false
                    }) { Text("Post", color = ArixGold) }
                },
                dismissButton = { TextButton(onClick = { showStatusDialog = false }) { Text("Cancel", color = ArixTextMuted) } }
            )
        }
    }
}

@Composable
private fun UpdatesPage(statuses: List<String>, onAdd: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth().clickable(onClick = onAdd).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(ArixSurface), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = ArixGold)
                }
                Spacer(Modifier.width(13.dp))
                Column {
                    Text("My status", color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text("Add a text update", color = ArixTextMuted, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = Color(0xFF29302B))
            Text("RECENT UPDATES", color = ArixGold, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 17.dp, bottom = 4.dp))
        }
        if (statuses.isEmpty()) {
            item { EmptyFeatureCard("No updates yet", "Text updates created on this device appear here. Photo/video status publishing will be connected in a later implementation batch.") }
        } else {
            items(statuses) { value ->
                Surface(color = ArixSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(value, color = Color.White, modifier = Modifier.padding(16.dp))
                }
            }
        }
    }
}

@Composable
private fun CommunitiesPage() {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Bring groups together", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        EmptyFeatureCard("Communities are being prepared", "The interface entry is ready. Community creation, group membership, announcements and admin controls need the server and messaging implementation before they can work.")
    }
}

@Composable
private fun EmptyFeatureCard(title: String, description: String) {
    Surface(color = ArixSurface, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold)
            Text(description, color = ArixTextMuted, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}
