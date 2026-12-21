package com.arixon.arixcall

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.UUID

private val OfflineUuid = UUID.fromString("8d53b4a1-6e2c-4a31-9f14-415249584341")

@Composable
internal fun OfflineServerScreen() {
    val context = LocalContext.current
    val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    var name by remember { mutableStateOf("ARIX User") }
    var scanning by remember { mutableStateOf(false) }
    var advertising by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Bluetooth is required for nearby discovery.") }
    var peers by remember { mutableStateOf<Map<String,String>>(emptyMap()) }
    val perms = remember { if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION) }
    var granted by remember { mutableStateOf(perms.all { ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED }) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = perms.all { ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED } }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { status = if (adapter?.isEnabled==true) "Bluetooth is on. Start discovery." else "Bluetooth remains off." }
    DisposableEffect(adapter, scanning, advertising, granted, name) {
        if (adapter==null || !granted) return@DisposableEffect onDispose { }
        var scanner: BluetoothLeScanner? = null
        var advertiser: BluetoothLeAdvertiser? = null
        val callback = object: ScanCallback() {
            override fun onScanResult(type:Int, result:ScanResult) {
                val bytes=result.scanRecord?.getServiceData(ParcelUuid(OfflineUuid)) ?: return
                val label=runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull()?.trim().orEmpty()
                if(label.isNotBlank()) peers=peers+(result.device.address to label)
            }
            override fun onScanFailed(code:Int) { status="BLE scan failed ($code)." }
        }
        val advCallback=object: AdvertiseCallback() {
            override fun onStartSuccess(settings:AdvertiseSettings) { status="Your device is visible to nearby ARIX CALL users." }
            override fun onStartFailure(code:Int) { advertising=false; status="BLE advertising failed ($code)." }
        }
        try {
            if(scanning) { scanner=adapter.bluetoothLeScanner; scanner?.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(OfflineUuid)).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback); status="Searching nearby devices…" }
            if(advertising) {
                advertiser=adapter.bluetoothLeAdvertiser
                val label=name.trim().take(12).ifBlank { "ARIX User" }
                val data=AdvertiseData.Builder().addServiceUuid(ParcelUuid(OfflineUuid)).addServiceData(ParcelUuid(OfflineUuid),label.toByteArray(Charsets.UTF_8)).setIncludeDeviceName(false).build()
                advertiser?.startAdvertising(AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(false).build(),data,advCallback) ?: run { advertising=false; status="BLE advertising is not supported." }
            }
        } catch(_:SecurityException) { status="Bluetooth permission missing."; scanning=false; advertising=false }
        onDispose { try { scanner?.stopScan(callback) } catch(_:Exception){}; try { advertiser?.stopAdvertising(advCallback) } catch(_:Exception){} }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Surface(color=Color(0xFF171717),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                Text("OFFLINE SERVER",color=Color(0xFFD8AE55),fontWeight=FontWeight.Bold,letterSpacing=2.sp)
                Text("Nearby discovery • Bluetooth Low Energy",color=Color.White,fontSize=13.sp)
                Text(status,color=Color(0xFFBBBBBB),fontSize=12.sp)
                if(adapter==null) Text("Bluetooth hardware not found.",color=Color(0xFFFF8A80)) else {
                    Button(onClick={ if(!granted) permissionLauncher.launch(perms) else if(adapter.isEnabled) status="Bluetooth is already on." else enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },modifier=Modifier.fillMaxWidth()) { Text(if(adapter.isEnabled) "Bluetooth is ON" else "Turn Bluetooth ON") }
                    OutlinedTextField(value=name,onValueChange={name=it.take(12)},label={Text("Your nearby display name (12 characters max)")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.fillMaxWidth()) {
                        Button(onClick={ if(!granted) permissionLauncher.launch(perms) else if(!adapter.isEnabled) status="Turn Bluetooth on first." else {peers=emptyMap();scanning=!scanning} },modifier=Modifier.weight(1f)) { Text(if(scanning) "Stop scan" else "Find users") }
                        OutlinedButton(onClick={ if(!granted) permissionLauncher.launch(perms) else if(!adapter.isEnabled) status="Turn Bluetooth on first." else advertising=!advertising },modifier=Modifier.weight(1f)) { Text(if(advertising) "Stop sharing" else "Show me nearby") }
                    }
                }
            }
        }
        Text("NEARBY ARIX CALL USERS (${peers.size})",color=Color(0xFFD8AE55),fontWeight=FontWeight.Bold,fontSize=11.sp)
        if(peers.isEmpty()) Text("No nearby ARIX CALL device found yet. Both phones must open this screen and enable Show me nearby.",color=Color(0xFF999999),fontSize=13.sp)
        LazyColumn(verticalArrangement=Arrangement.spacedBy(7.dp)) { items(peers.entries.toList(),key={it.key}) { p -> Surface(color=Color(0xFF171717),shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()) { Column(Modifier.padding(13.dp)) { Text(p.value,color=Color.White,fontWeight=FontWeight.SemiBold); Text("Nearby via BLE • connection request not available yet",color=Color(0xFF999999),fontSize=11.sp) } } } }
        Text("This build discovers and advertises names only. Connection requests, offline chat and audio/video calls are not implemented yet.",color=Color(0xFF999999),fontSize=11.sp)
    }
}