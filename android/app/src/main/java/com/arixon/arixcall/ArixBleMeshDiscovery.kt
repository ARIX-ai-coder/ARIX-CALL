package com.arixon.arixcall

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * ARIX BLE mesh discovery beacon.
 *
 * This advertises only a short-lived random node token and protocol capabilities.
 * It does not advertise account UIDs, names, or other profile data.
 * The beacon is a discovery layer only; message transport remains on the existing
 * authenticated Nearby Connections channel until the GATT transport is implemented.
 */
internal class ArixBleMeshDiscovery(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onPeerFound: (nodeId: String, rssi: Int, capabilities: Int) -> Unit,
    private val onPeerLost: (nodeId: String) -> Unit
) {
    companion object {
        private const val PROTOCOL_VERSION: Byte = 1
        private const val LOST_AFTER_MS = 18_000L
        private val SERVICE_UUID = java.util.UUID.fromString("7f3a2c10-8b6d-4e91-a2c4-415249580201")
        private val SERVICE = ParcelUuid(SERVICE_UUID)
    }

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val advertiser: BluetoothLeAdvertiser? get() = adapter?.bluetoothLeAdvertiser
    private val scanner: BluetoothLeScanner? get() = adapter?.bluetoothLeScanner
    private val random = SecureRandom()
    private val lastSeen = ConcurrentHashMap<String, Long>()
    private val expiryTasks = ConcurrentHashMap<String, Runnable>()
    private var advertising = false
    private var scanning = false

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            advertising = true
            onStatus("ARIX BLE beacon is active.")
        }

        override fun onStartFailure(errorCode: Int) {
            advertising = false
            onStatus("BLE advertising could not start (code $errorCode).")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val payload = result.scanRecord?.getServiceData(SERVICE) ?: return
            if (payload.size != 9 || payload[0] != PROTOCOL_VERSION) return
            val capabilities = payload[1].toInt() and 0xff
            val nodeId = payload.copyOfRange(2, 9).joinToString("") { "%02X".format(it) }
            if (nodeId.isBlank()) return

            lastSeen[nodeId] = System.currentTimeMillis()
            expiryTasks.remove(nodeId)?.let(handler::removeCallbacks)
            val expiry = Runnable {
                val seenAt = lastSeen[nodeId] ?: return@Runnable
                if (System.currentTimeMillis() - seenAt >= LOST_AFTER_MS) {
                    lastSeen.remove(nodeId)
                    expiryTasks.remove(nodeId)
                    onPeerLost(nodeId)
                }
            }
            expiryTasks[nodeId] = expiry
            handler.postDelayed(expiry, LOST_AFTER_MS)
            onPeerFound(nodeId, result.rssi, capabilities)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            onStatus("BLE scan failed (code $errorCode).")
        }
    }

    fun start() {
        try {
            if (adapter == null || !adapter.isEnabled) {
                onStatus("Turn Bluetooth on to start ARIX BLE mesh discovery.")
                return
            }
            val nodeToken = ByteArray(7).also(random::nextBytes)
            // Bit 0: public-room messages. Bit 1: relay-capable node.
            val payload = byteArrayOf(PROTOCOL_VERSION, 0x03) + nodeToken
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceData(SERVICE, payload)
                .build()
            val settingsBuilder = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
                .setTimeout(0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                settingsBuilder.setConnectable(false)
            }
            val settings = settingsBuilder.build()

            val localAdvertiser = advertiser
            if (localAdvertiser != null && !advertising) {
                localAdvertiser.startAdvertising(settings, data, advertiseCallback)
            } else if (localAdvertiser == null) {
                onStatus("This phone cannot advertise BLE packets; scan-only discovery may still work.")
            }

            val localScanner = scanner
            if (localScanner != null && !scanning) {
                val filter = ScanFilter.Builder()
                    .setServiceData(SERVICE, byteArrayOf(PROTOCOL_VERSION), byteArrayOf(0xff.toByte()))
                    .build()
                val scanSettings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                localScanner.startScan(listOf(filter), scanSettings, scanCallback)
                scanning = true
            } else if (localScanner == null) {
                onStatus("This phone does not provide a BLE scanner.")
            }
            if (scanning) onStatus("ARIX BLE mesh discovery is searching for nearby ARIX nodes.")
        } catch (error: SecurityException) {
            onStatus("Grant Nearby Bluetooth permissions to start BLE mesh discovery.")
        } catch (error: IllegalStateException) {
            onStatus("BLE is busy. Stop other nearby scans and try again.")
        } catch (error: Exception) {
            onStatus("BLE discovery could not start: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    fun stop() {
        try {
            if (scanning) scanner?.stopScan(scanCallback)
            if (advertising) advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: SecurityException) {
            // Permission may have been revoked while discovery was active.
        } finally {
            scanning = false
            advertising = false
            expiryTasks.values.forEach(handler::removeCallbacks)
            expiryTasks.clear()
            lastSeen.keys.toList().forEach(onPeerLost)
            lastSeen.clear()
            onStatus("ARIX BLE mesh discovery stopped.")
        }
    }
}
