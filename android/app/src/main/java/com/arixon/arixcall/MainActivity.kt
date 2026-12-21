package com.arixon.arixcall

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF090909)
private val Panel = Color(0xFF171717)
private val Gold = Color(0xFFD8AE55)
private val Muted = Color(0xFF999999)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ArixCallApp() }
    }
}

@Composable
private fun ArixCallApp() {
    var selected by remember { mutableIntStateOf(0) }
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
                Spacer(Modifier.height(34.dp))
                Text(
                    when (selected) { 0 -> "Stay connected."; 1 -> "Your conversations."; else -> "People"; },
                    color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when (selected) {
                        0 -> "Your calling space, designed for clarity."
                        1 -> "Your messages will appear here when chat is connected."
                        else -> "Your saved contacts will appear here."
                    },
                    color = Muted, fontSize = 14.sp
                )
                Spacer(Modifier.height(24.dp))
                if (selected == 0) {
                    Surface(
                        color = Panel,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF383027), RoundedCornerShape(20.dp))
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text("CALLING", color = Gold, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(12.dp))
                            Text("Real-time calling is not connected yet.", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "This foundation build contains the app interface only. WebRTC, account sign-in, chat and verified end-to-end encryption still need implementation and testing.",
                                color = Muted, fontSize = 13.sp, lineHeight = 19.sp
                            )
                            Spacer(Modifier.height(18.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(Gold, CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Text("Development build • Not for private communication", color = Gold, fontSize = 11.sp)
                            }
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
