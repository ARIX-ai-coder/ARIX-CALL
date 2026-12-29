package com.arixon.arixcall

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager

private data class OfflineIncomingRequest(
    val endpointId: String,
    val endpointName: String,
    val authenticationCode: String
)

@Composable
internal fun OfflineServerScreen() {
    val context = LocalContext.current
    val status = remember { mutableStateOf("Start visibility on one phone and discovery on the other.") }
    val peers = remember { mutableStateMapOf<String, String>() }
    val blePeers = remember { mutableStateMapOf<String, String>() }
    val gattPeers = remember { mutableStateMapOf<String, Pair<android.bluetooth.BluetoothDevice, Int>>() }
    val gattConnected = remember { mutableStateOf(false) }
    val gattClientReassembler = remember { ArixGattPacketReassembler() }
    val gattServerReassemblers = remember { java.util.concurrent.ConcurrentHashMap<String, ArixGattPacketReassembler>() }
    val gattStatus = remember { mutableStateOf("GATT transport is idle. It is not yet enabled for chat messages.") }
    val connected = remember { mutableStateListOf<String>() }
    val messages = remember { mutableStateListOf<String>() }
    val roomStore = remember(context) { OfflineRoomStore(context) }
    val publicRoomMessages = remember { mutableStateListOf<OfflineRoomMessage>() }
    LaunchedEffect(roomStore) { publicRoomMessages.addAll(roomStore.getRecent()) }
    val bleDiscovery = remember(context) {
        ArixBleMeshDiscovery(
            context = context,
            onStatus = { status.value = it },
            onPeerFound = { nodeId, rssi, capabilities ->
                val modes = buildList {
                    if (capabilities and 0x01 != 0) add("Room")
                    if (capabilities and 0x02 != 0) add("Relay")
                }.joinToString(" • ")
                blePeers[nodeId] = "Node ${nodeId.take(8)} • ${rssi} dBm" + if (modes.isBlank()) "" else " • $modes"
            },
            onPeerLost = { nodeId -> blePeers.remove(nodeId) }
        )
    }
    val gattScanner = remember(context) {
        ArixBleGattScanner(
            context = context,
            onStatus = { gattStatus.value = it },
            onDeviceFound = { device, rssi ->
                gattPeers[device.address] = device to rssi
            },
            onDeviceLost = { key -> gattPeers.remove(key) }
        )
    }
    val gattServer = remember(context) {
        ArixBleGattServer(
            context = context,
            onStatus = { gattStatus.value = it },
            onPeerState = { device, isConnected ->
                if (isConnected) {
                    gattStatus.value = "A GATT peer connected. Identity verification is still required."
                } else {
                    gattServerReassemblers.remove(device.address)?.clear()
                }
            },
            onBytesReceived = { device, bytes ->
                val reassembler = gattServerReassemblers.getOrPut(device.address) { ArixGattPacketReassembler() }
                try {
                    val packet = reassembler.accept(bytes)
                    if (packet != null) gattStatus.value = "Complete GATT packet reassembled (${packet.size} bytes). Secure session verification is still required; packet was not passed to chat."
                } catch (error: IllegalArgumentException) {
                    gattStatus.value = "Rejected malformed GATT packet: ${error.message ?: "invalid chunk"}"
                }
            }
        )
    }
    val gattClient = remember(context) {
        ArixBleGattClient(
            context = context,
            onStatus = { gattStatus.value = it },
            onConnectionChanged = {
                gattConnected.value = it
                if (!it) gattClientReassembler.clear()
            },
            onBytesReceived = { bytes ->
                try {
                    val packet = gattClientReassembler.accept(bytes)
                    if (packet != null) gattStatus.value = "Complete GATT notification packet reassembled (${packet.size} bytes). Secure session verification is still required; packet was not passed to chat."
                } catch (error: IllegalArgumentException) {
                    gattStatus.value = "Rejected malformed GATT notification: ${error.message ?: "invalid chunk"}"
                }
            }
        )
    }
    val incoming = remember { mutableStateOf<OfflineIncomingRequest?>(null) }
    val displayName = remember { mutableStateOf("ARIX CALL user") }
    val draft = remember { mutableStateOf("") }

    val permissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }.toTypedArray()
    }
    fun hasPermissions(): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
    var permissionGranted by remember { mutableStateOf(hasPermissions()) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissionGranted = hasPermissions() }

    val manager = remember(context) {
        OfflineNearbyManager(
            context = context,
            onStatus = { status.value = it },
            onPeerFound = { id, name -> peers[id] = name },
            onPeerLost = { id -> peers.remove(id) },
            onIncomingRequest = { id, name, code ->
                incoming.value = OfflineIncomingRequest(id, name, code)
            },
            onConnected = { id -> if (!connected.contains(id)) connected.add(id) },
            onPeerDisconnected = { id -> connected.remove(id) },
            onTextReceived = { id, text ->
                val name = peers[id] ?: "Nearby user"
                messages.add("$name: $text")
            },
            hasSeenRoomMessage = { messageId -> roomStore.hasMessage(messageId) },
            onRoomMessage = { messageId, sender, text, isMine ->
                val message = OfflineRoomMessage(messageId, sender, text, System.currentTimeMillis(), isMine)
                if (roomStore.insert(message)) {
                    publicRoomMessages.add(message)
                    true
                } else {
                    false
                }
            }
        )
    }

    DisposableEffect(manager) {
        onDispose { manager.stopAll(); bleDiscovery.stop(); gattScanner.stop(); gattClient.close(); gattServer.close(); gattClientReassembler.clear(); gattServerReassemblers.clear() }
    }

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(color = Color(0xFF171717), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("OFFLINE SERVER", color = Color(0xFFD8AE55), fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("Nearby peer-to-peer • no cloud signaling", color = Color.White, fontSize = 13.sp)
                Text(status.value, color = Color(0xFFBBBBBB), fontSize = 12.sp)
                OutlinedTextField(
                    value = displayName.value,
                    onValueChange = { displayName.value = it.take(24) },
                    label = { Text("Your nearby display name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!permissionGranted) {
                    Button(onClick = { permissionLauncher.launch(permissions) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Grant nearby permissions")
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { manager.startAdvertising(displayName.value) }, modifier = Modifier.weight(1f)) {
                            Text("Show me nearby")
                        }
                        OutlinedButton(onClick = { manager.startDiscovery() }, modifier = Modifier.weight(1f)) {
                            Text("Find users")
                        }
                    }
                    OutlinedButton(
                        onClick = { manager.stopAll(); bleDiscovery.stop(); gattScanner.stop(); gattClient.close(); gattServer.close(); gattClientReassembler.clear(); gattServerReassemblers.clear(); peers.clear(); blePeers.clear(); gattPeers.clear(); connected.clear(); status.value = "Nearby services stopped."; gattStatus.value = "BLE GATT services stopped." },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Stop Offline Server") }
                }
                OutlinedButton(
                    onClick = { bleDiscovery.start() },
                    enabled = permissionGranted,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (permissionGranted) "Start ARIX BLE Mesh Discovery" else "Grant permissions to use BLE discovery") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { gattServer.start() },
                        enabled = permissionGranted,
                        modifier = Modifier.weight(1f)
                    ) { Text("Start GATT Server") }
                    OutlinedButton(
                        onClick = { gattScanner.start() },
                        enabled = permissionGranted,
                        modifier = Modifier.weight(1f)
                    ) { Text("Scan GATT Peers") }
                }
                OutlinedButton(
                    onClick = { gattScanner.stop(); gattPeers.clear(); gattClient.close(); gattClientReassembler.clear(); gattServerReassemblers.clear(); gattStatus.value = "GATT scan stopped and client disconnected." },
                    enabled = permissionGranted,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Stop GATT Scan / Disconnect Client") }
                Text(gattStatus.value, color = Color(0xFFBBBBBB), fontSize = 11.sp)
            }
        }

        Text("ARIX BLE MESH NODES (${blePeers.size})", color = Color(0xFFD8AE55), fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Text("BLE beacons discover nearby nodes. Chat transport still uses the authenticated Nearby connection.", color = Color(0xFF999999), fontSize = 11.sp)
        if (blePeers.isNotEmpty()) {
            blePeers.values.forEach { node ->
                Text(node, color = Color.White, fontSize = 12.sp)
            }
        } else {
            Text("No ARIX BLE nodes detected yet.", color = Color(0xFF999999), fontSize = 12.sp)
        }

        Text("ARIX CONNECTABLE GATT PEERS (${gattPeers.size})", color = Color(0xFFD8AE55), fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Text("Connectable BLE transport diagnostic only. No chat data, identity claims, or plaintext messages are sent over this path yet.", color = Color(0xFF999999), fontSize = 11.sp)
        if (gattPeers.isEmpty()) {
            Text("No connectable ARIX GATT peers detected. On another phone, start its GATT Server.", color = Color(0xFF999999), fontSize = 12.sp)
        } else {
            gattPeers.entries.toList().forEach { entry ->
                Surface(color = Color(0xFF171717), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("ARIX BLE device", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text("Signal: ${entry.value.second} dBm", color = Color(0xFF999999), fontSize = 11.sp)
                        }
                        Button(
                            onClick = { gattClient.connect(entry.value.first) },
                            enabled = !gattConnected.value
                        ) { Text("Connect") }
                    }
                }
            }
        }
        if (gattConnected.value) {
            Text("GATT link connected • transport only • not E2EE chat", color = Color(0xFFFFCC80), fontSize = 11.sp)
        }

        Text("NEARBY ARIX CALL USERS (${peers.size})", color = Color(0xFFD8AE55), fontWeight = FontWeight.Bold, fontSize = 11.sp)
        if (peers.isEmpty()) {
            Text("On the second phone, open Offline Server and tap Show me nearby.", color = Color(0xFF999999), fontSize = 13.sp)
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            items(peers.entries.toList(), key = { it.key }) { peer ->
                Surface(color = Color(0xFF171717), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(13.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(peer.value, color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(if (connected.contains(peer.key)) "Connected securely" else "Nearby device", color = Color(0xFF999999), fontSize = 11.sp)
                        }
                        if (!connected.contains(peer.key)) {
                            Button(onClick = { manager.requestConnection(peer.key, displayName.value) }) {
                                Text("Request")
                            }
                        }
                    }
                }
            }
        }

        if (connected.isNotEmpty()) {
            Text("ARIX NEARBY PUBLIC ROOM", color = Color(0xFFD8AE55), fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text("Public messages are shared with connected nearby peers and relayed up to 4 hops.", color = Color(0xFF999999), fontSize = 11.sp)
            LazyColumn(Modifier.heightIn(max = 180.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(publicRoomMessages, key = { it.id }) { message ->
                    Surface(color = Color(0xFF171717), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(if (message.isMine) "You" else message.sender, color = Color(0xFFD8AE55), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(message.body, color = Color.White, fontSize = 13.sp)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft.value,
                    onValueChange = { draft.value = it.take(1000) },
                    label = { Text("Message to everyone nearby") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(onClick = {
                    val message = draft.value.trim()
                    if (message.isNotEmpty()) {
                        val messageId = manager.sendPublicRoomMessage(displayName.value, message)
                        if (messageId != null) {
                            val saved = OfflineRoomMessage(messageId, displayName.value, message, System.currentTimeMillis(), true)
                            if (roomStore.insert(saved)) publicRoomMessages.add(saved)
                            draft.value = ""
                        }
                    }
                }) { Text("Send") }
            }
        } else {
            Text("Chat becomes available after the other user accepts and both devices verify the same authentication code.", color = Color(0xFF999999), fontSize = 11.sp)
        }
    }

    incoming.value?.let { request ->
        AlertDialog(
            onDismissRequest = { },
            containerColor = Color(0xFF171717),
            title = { Text("Offline connection request", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${request.endpointName} wants to connect.", color = Color.White)
                    Text("Compare this 6-digit code on BOTH phones:", color = Color(0xFFBBBBBB), fontSize = 12.sp)
                    Text(request.authenticationCode, color = Color(0xFFD8AE55), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("Accept only if the code matches the other phone.", color = Color(0xFFFFCC80), fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    manager.acceptConnection(request.endpointId)
                    incoming.value = null
                }) { Text("Accept", color = Color(0xFFD8AE55)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    manager.rejectConnection(request.endpointId)
                    incoming.value = null
                }) { Text("Reject", color = Color.White) }
            }
        )
    }
}
