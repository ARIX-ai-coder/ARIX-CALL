package com.arixon.arixcall

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * First-stage connectable BLE GATT server for ARIX mesh transport.
 *
 * This class only exposes a bounded byte transport. It does not authenticate peers,
 * encrypt payloads, or replace the authenticated Nearby Connections path yet.
 * Callers must pass already-protected ARIX session ciphertext, never plaintext secrets.
 */
internal class ArixBleGattServer(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onPeerState: (BluetoothDevice, Boolean) -> Unit,
    private val onBytesReceived: (BluetoothDevice, ByteArray) -> Unit
) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7f3a2c10-8b6d-4e91-a2c4-415249580202")
        val WRITE_UUID: UUID = UUID.fromString("7f3a2c10-8b6d-4e91-a2c4-415249580203")
        val NOTIFY_UUID: UUID = UUID.fromString("7f3a2c10-8b6d-4e91-a2c4-415249580204")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val MAX_WRITE_BYTES = 512
    }

    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(BluetoothManager::class.java)
    private val adapter get() = bluetoothManager?.adapter
    private val advertiser: BluetoothLeAdvertiser? get() = adapter?.bluetoothLeAdvertiser
    private val connectedDevices = CopyOnWriteArraySet<BluetoothDevice>()
    private val notificationSubscribers = CopyOnWriteArraySet<BluetoothDevice>()
    @Volatile private var server: BluetoothGattServer? = null
    @Volatile private var serviceReady = false
    @Volatile private var advertising = false
    @Volatile private var started = false
    private lateinit var writeCharacteristic: BluetoothGattCharacteristic
    private lateinit var notifyCharacteristic: BluetoothGattCharacteristic

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            advertising = true
            onStatus("ARIX connectable BLE GATT service is advertising.")
        }

        override fun onStartFailure(errorCode: Int) {
            advertising = false
            onStatus("ARIX BLE GATT advertising failed (code $errorCode).")
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (service.uuid != SERVICE_UUID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                serviceReady = true
                startAdvertising()
            } else {
                onStatus("ARIX BLE GATT service registration failed (status $status).")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                connectedDevices.remove(device)
                notificationSubscribers.remove(device)
                onPeerState(device, false)
                onStatus("BLE GATT connection ended with status $status.")
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDevices.add(device)
                    onPeerState(device, true)
                    onStatus("A BLE GATT peer connected. Verify identity before exchanging messages.")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connectedDevices.remove(device)
                    notificationSubscribers.remove(device)
                    onPeerState(device, false)
                    onStatus("A BLE GATT peer disconnected.")
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (descriptor.uuid != CCCD_UUID || offset != 0 || preparedWrite) {
                if (responseNeeded) server?.sendResponse(
                    device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null
                )
                return
            }
            val enabled = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            val disabled = value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            if (!enabled && !disabled) {
                if (responseNeeded) server?.sendResponse(
                    device, requestId, BluetoothGatt.GATT_FAILURE, 0, null
                )
                return
            }
            if (enabled) notificationSubscribers.add(device) else notificationSubscribers.remove(device)
            if (responseNeeded) server?.sendResponse(
                device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value
            )
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (characteristic.uuid != WRITE_UUID || preparedWrite || offset != 0 ||
                value.isEmpty() || value.size > MAX_WRITE_BYTES
            ) {
                if (responseNeeded) server?.sendResponse(
                    device, requestId, BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, 0, null
                )
                return
            }
            if (responseNeeded) server?.sendResponse(
                device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null
            )
            onBytesReceived(device, value.copyOf())
        }
    }

    @Synchronized
    fun start() {
        if (started) {
            onStatus("ARIX BLE GATT server is already starting or active.")
            return
        }
        try {
            val localAdapter = adapter
            if (localAdapter == null || !localAdapter.isEnabled) {
                onStatus("Turn Bluetooth on before starting the ARIX GATT server.")
                return
            }
            val localAdvertiser = advertiser
            if (localAdvertiser == null) {
                onStatus("This phone does not support BLE peripheral advertising.")
                return
            }
            val localServer = bluetoothManager?.openGattServer(appContext, gattCallback)
            if (localServer == null) {
                onStatus("Android could not open the BLE GATT server.")
                return
            }
            server = localServer
            writeCharacteristic = BluetoothGattCharacteristic(
                WRITE_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            notifyCharacteristic = BluetoothGattCharacteristic(
                NOTIFY_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ
            ).also { characteristic ->
                characteristic.addDescriptor(
                    BluetoothGattDescriptor(
                        CCCD_UUID,
                        BluetoothGattDescriptor.PERMISSION_READ or
                            BluetoothGattDescriptor.PERMISSION_WRITE
                    )
                )
            }
            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
                .apply {
                    addCharacteristic(writeCharacteristic)
                    addCharacteristic(notifyCharacteristic)
                }
            started = true
            if (!localServer.addService(service)) {
                started = false
                localServer.close()
                server = null
                onStatus("Android rejected ARIX GATT service registration.")
            } else {
                onStatus("Preparing ARIX BLE GATT service…")
            }
        } catch (error: SecurityException) {
            close()
            onStatus("Grant Bluetooth Nearby permissions to start the GATT server.")
        } catch (error: Exception) {
            close()
            onStatus("ARIX GATT server could not start: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    private fun startAdvertising() {
        if (!started || !serviceReady || advertising) return
        try {
            val settingsBuilder = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
                .setTimeout(0)
            // setConnectable was added in API 26; older Android BLE advertisements
            // are connectable by default.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                settingsBuilder.setConnectable(true)
            }
            val settings = settingsBuilder.build()
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()
            advertiser?.startAdvertising(settings, data, advertiseCallback)
        } catch (error: SecurityException) {
            onStatus("Bluetooth advertising permission is missing.")
        } catch (error: Exception) {
            onStatus("GATT advertising could not start: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    /** Sends one bounded notification to peers that enabled the notification descriptor. */
    fun notifyPeer(device: BluetoothDevice, payload: ByteArray): Boolean {
        if (payload.isEmpty() || payload.size > MAX_WRITE_BYTES ||
            !connectedDevices.contains(device) || !notificationSubscribers.contains(device)
        ) return false
        return try {
            val localServer = server ?: return false
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                localServer.notifyCharacteristicChanged(device, notifyCharacteristic, false, payload) ==
                    android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                notifyCharacteristic.value = payload.copyOf()
                @Suppress("DEPRECATION")
                localServer.notifyCharacteristicChanged(device, notifyCharacteristic, false)
            }
        } catch (_: SecurityException) {
            onStatus("Bluetooth connection permission was revoked.")
            false
        }
    }

    @Synchronized
    fun close() {
        try {
            if (advertising) advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: SecurityException) {
            // Permission can be revoked while the service is active.
        }
        advertising = false
        serviceReady = false
        started = false
        connectedDevices.forEach { onPeerState(it, false) }
        connectedDevices.clear()
        notificationSubscribers.clear()
        try {
            server?.close()
        } catch (_: SecurityException) {
            // Closing is best effort during permission changes.
        } finally {
            server = null
        }
    }
}
