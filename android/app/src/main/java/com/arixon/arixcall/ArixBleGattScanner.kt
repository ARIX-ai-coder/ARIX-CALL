package com.arixon.arixcall

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds connectable ARIX GATT peripherals by the dedicated GATT service UUID.
 * This is discovery only; a discovered radio device is not yet a verified ARIX user.
 */
internal class ArixBleGattScanner(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onDeviceFound: (BluetoothDevice, Int) -> Unit,
    private val onDeviceLost: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val scanner: BluetoothLeScanner? get() = adapter?.bluetoothLeScanner
    private val seen = ConcurrentHashMap<String, Long>()
    @Volatile private var scanning = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = try {
                device.address
            } catch (_: SecurityException) {
                return
            }
            seen[address] = System.currentTimeMillis()
            onDeviceFound(device, result.rssi)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            onStatus("ARIX GATT scan failed (code $errorCode).")
        }
    }

    @Synchronized
    fun start() {
        if (scanning) {
            onStatus("ARIX GATT scan is already active.")
            return
        }
        try {
            if (adapter == null || !adapter.isEnabled) {
                onStatus("Turn Bluetooth on to find ARIX GATT peers.")
                return
            }
            val localScanner = scanner
            if (localScanner == null) {
                onStatus("This phone does not support BLE scanning.")
                return
            }
            val filter = ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(ArixBleGattServer.SERVICE_UUID))
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            localScanner.startScan(listOf(filter), settings, callback)
            scanning = true
            onStatus("Searching for connectable ARIX GATT peers.")
        } catch (error: SecurityException) {
            onStatus("Grant Nearby Bluetooth permissions to scan for GATT peers.")
        } catch (error: Exception) {
            onStatus("ARIX GATT scan could not start: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    @Synchronized
    fun stop() {
        try {
            if (scanning) scanner?.stopScan(callback)
        } catch (_: SecurityException) {
            // Permission may have been revoked while scanning.
        } finally {
            scanning = false
            seen.keys.toList().forEach(onDeviceLost)
            seen.clear()
            onStatus("ARIX GATT scan stopped.")
        }
    }
}
