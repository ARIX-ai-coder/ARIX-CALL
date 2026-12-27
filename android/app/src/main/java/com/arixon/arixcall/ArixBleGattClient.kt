package com.arixon.arixcall

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque

/**
 * First-stage ARIX BLE GATT central/client.
 *
 * Connects to a device discovered by the ARIX BLE scanner, discovers the ARIX
 * service, negotiates MTU, subscribes to notifications, and serializes bounded
 * characteristic writes. This is a transport primitive only: it does not establish
 * identity, authorize a contact, or encrypt data. Send only authenticated-session
 * ciphertext through it. The caller must frame/reassemble larger ARIX mesh frames.
 */
internal class ArixBleGattClient(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onConnectionChanged: (Boolean) -> Unit,
    private val onBytesReceived: (ByteArray) -> Unit
) {
    companion object {
        private const val REQUESTED_MTU = 247
        private const val FALLBACK_MTU = 23
        private const val MAX_QUEUED_CHUNKS = 64
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var mtu = FALLBACK_MTU
    private var connected = false
    private var notificationsEnabled = false
    private var writeInFlight = false
    private val writeQueue = ArrayDeque<ByteArray>()

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onStatus("BLE GATT connection failed (status $status).")
                closeInternal()
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connected = true
                    onConnectionChanged(true)
                    onStatus("Connected to BLE peer; discovering ARIX GATT service.")
                    val started = try {
                        g.discoverServices()
                    } catch (_: SecurityException) {
                        false
                    }
                    if (!started) onStatus("Could not start BLE GATT service discovery.")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    onStatus("BLE GATT peer disconnected.")
                    closeInternal()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onStatus("BLE GATT service discovery failed (status $status).")
                closeInternal()
                return
            }
            val service = g.getService(ArixBleGattServer.SERVICE_UUID)
            val writer = service?.getCharacteristic(ArixBleGattServer.WRITE_UUID)
            val notifier = service?.getCharacteristic(ArixBleGattServer.NOTIFY_UUID)
            if (writer == null || notifier == null) {
                onStatus("The nearby device does not expose the ARIX GATT service.")
                closeInternal()
                return
            }
            writeCharacteristic = writer
            notifyCharacteristic = notifier
            try {
                g.requestMtu(REQUESTED_MTU)
            } catch (_: SecurityException) {
                onStatus("Bluetooth permission is required to negotiate MTU.")
                enableNotifications(g)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) {
            mtu = if (status == BluetoothGatt.GATT_SUCCESS) value.coerceAtLeast(FALLBACK_MTU) else FALLBACK_MTU
            onStatus("ARIX BLE GATT MTU: $mtu bytes.")
            enableNotifications(g)
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (descriptor.uuid != ArixBleGattServer.CCCD_UUID) return
            notificationsEnabled = status == BluetoothGatt.GATT_SUCCESS
            if (notificationsEnabled) {
                onStatus("ARIX BLE GATT transport is ready. Verify peer identity before messaging.")
                pumpWrites()
            } else {
                onStatus("Could not enable ARIX BLE notifications (status $status).")
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == ArixBleGattServer.NOTIFY_UUID) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value?.copyOf() ?: return
                onBytesReceived(bytes)
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == ArixBleGattServer.NOTIFY_UUID) {
                onBytesReceived(value.copyOf())
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid != ArixBleGattServer.WRITE_UUID) return
            writeInFlight = false
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onStatus("BLE GATT packet write failed (status $status).")
                writeQueue.clear()
                return
            }
            pumpWrites()
        }
    }

    @Synchronized
    fun connect(device: BluetoothDevice) {
        if (gatt != null) {
            onStatus("Disconnect the current BLE peer before connecting to another.")
            return
        }
        try {
            onStatus("Connecting to nearby ARIX BLE peer…")
            gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) onStatus("Android could not create a BLE GATT connection.")
        } catch (error: SecurityException) {
            onStatus("Grant Bluetooth Nearby permissions to connect.")
        } catch (error: Exception) {
            onStatus("BLE GATT connection could not start: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    private fun enableNotifications(g: BluetoothGatt) {
        val characteristic = notifyCharacteristic ?: return
        try {
            if (!g.setCharacteristicNotification(characteristic, true)) {
                onStatus("Android rejected BLE notification subscription.")
                return
            }
            val descriptor = characteristic.getDescriptor(ArixBleGattServer.CCCD_UUID)
            if (descriptor == null) {
                onStatus("ARIX GATT notification descriptor is missing.")
                return
            }
            val initiated = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                    android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(descriptor)
            }
            if (!initiated) onStatus("Could not subscribe to ARIX BLE notifications.")
        } catch (error: SecurityException) {
            onStatus("Bluetooth permission is required to enable notifications.")
        }
    }

    /**
     * Queues one complete already-encrypted packet. Fragmentation is sized to the
     * negotiated ATT value (MTU - 3); enqueue is atomic so partial packets are not
     * silently left in the queue. Large packets are rejected when the bounded queue
     * cannot hold all fragments; caller may retry after the queue drains.
     */
    @Synchronized
    fun sendPacket(ciphertext: ByteArray): Boolean {
        if (!connected || !notificationsEnabled || ciphertext.isEmpty()) return false
        val maxGattValueBytes = (mtu - 3).coerceAtLeast(20)
        val chunks = try {
            ArixGattPacketCodec.fragment(ciphertext, maxGattValueBytes)
        } catch (error: IllegalArgumentException) {
            onStatus("BLE packet could not be framed: ${error.message ?: "invalid packet"}.")
            return false
        }
        if (chunks.any { it.size > maxGattValueBytes }) return false
        if (writeQueue.size + chunks.size > MAX_QUEUED_CHUNKS) {
            onStatus("BLE send queue is full for this packet; retry after pending writes drain.")
            return false
        }
        chunks.forEach { writeQueue.addLast(it) }
        onStatus("Queued encrypted BLE packet (${chunks.size} chunks).")
        pumpWrites()
        return true
    }

    /** Queues one pre-framed transport chunk. */
    @Synchronized
    fun sendChunk(bytes: ByteArray): Boolean {
        val maxChunk = (mtu - 3).coerceAtLeast(20)
        if (!connected || !notificationsEnabled || bytes.isEmpty() || bytes.size > maxChunk) {
            return false
        }
        if (writeQueue.size >= MAX_QUEUED_CHUNKS) {
            onStatus("BLE send queue is full; wait for pending packets.")
            return false
        }
        writeQueue.addLast(bytes.copyOf())
        pumpWrites()
        return true
    }

    @Synchronized
    private fun pumpWrites() {
        if (writeInFlight || !connected || !notificationsEnabled || writeQueue.isEmpty()) return
        val g = gatt ?: return
        val characteristic = writeCharacteristic ?: return
        val next = writeQueue.peekFirst() ?: return
        try {
            val started = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(
                    characteristic,
                    next,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                characteristic.value = next.copyOf()
                @Suppress("DEPRECATION")
                g.writeCharacteristic(characteristic)
            }
            if (started) {
                writeQueue.removeFirst()
                writeInFlight = true
            } else {
                onStatus("Android could not queue the next BLE packet.")
            }
        } catch (error: SecurityException) {
            onStatus("Bluetooth permission was revoked during packet sending.")
            writeQueue.clear()
        }
    }

    @Synchronized
    fun close() {
        closeInternal()
    }

    @Synchronized
    private fun closeInternal() {
        val old = gatt
        gatt = null
        connected = false
        notificationsEnabled = false
        writeInFlight = false
        writeQueue.clear()
        writeCharacteristic = null
        notifyCharacteristic = null
        mtu = FALLBACK_MTU
        try {
            old?.disconnect()
        } catch (_: SecurityException) {
            // Best effort during permission changes.
        }
        try {
            old?.close()
        } catch (_: SecurityException) {
            // Best effort during permission changes.
        }
        onConnectionChanged(false)
    }
}
