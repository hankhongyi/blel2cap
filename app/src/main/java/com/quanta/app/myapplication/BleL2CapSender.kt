package com.quanta.app.myapplication

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.app.ActivityCompat
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.concurrent.thread

class BleL2CapSender(private val context: Context) {

    companion object {
        private const val TAG = "BleL2CapSender"
        val SERVICE_UUID: UUID = UUID.fromString("0000feed-0000-1000-8000-00805f9b34fb")
        val CHARACTERISTIC_UUID: UUID = UUID.fromString("0000beef-0000-1000-8000-00805f9b34fb")
    }

    private var bluetoothManager: BluetoothManager? = null
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var serverSocket: BluetoothServerSocket? = null
    private var gattServer: BluetoothGattServer? = null
    private var l2capSocket: BluetoothSocket? = null
    private var l2capOutputStream: OutputStream? = null
    private var psm: Int = -1
    private var connectedDevice: BluetoothDevice? = null
    private val dataToSend = ByteArray(500 * 1024) { (it % 256).toByte() } // 500KB dummy data
    private var isL2capConnected = false

    interface SenderCallback {
        fun onPsmReady(psm: Int)
        fun onAdvertisingStarted()
        fun onAdvertisingFailed(errorCode: Int)
        fun onClientConnected(device: BluetoothDevice)
        fun onL2capConnected()
        fun onDataSendStarted()
        fun onDataSendProgress(bytesSent: Int, totalBytes: Int)
        fun onDataSendCompleted(totalBytes: Int)
        fun onError(error: String)
    }

    private var callback: SenderCallback? = null

    fun setCallback(callback: SenderCallback) {
        this.callback = callback
    }

    /**
     * Initialize the sender and open L2CAP channel to get PSM value
     */
    fun initialize() {
        try {
            bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter

            if (bluetoothAdapter == null) {
                callback?.onError("Bluetooth not supported")
                return
            }

            // Check permissions based on Android version
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                // On Android 11 and below, BLUETOOTH permission is needed
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            }

            if (!hasPermission) {
                val permissionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    "BLUETOOTH_CONNECT"
                } else {
                    "BLUETOOTH"
                }
                callback?.onError("$permissionName permission not granted")
                return
            }

            // Open L2CAP channel and get PSM
            thread {
                try {
                    serverSocket = bluetoothAdapter?.listenUsingInsecureL2capChannel()
                    psm = serverSocket?.psm ?: -1

                    if (psm == -1) {
                        callback?.onError("Failed to get PSM value")
                        return@thread
                    }

                    Log.d(TAG, "L2CAP Server Socket opened with PSM: $psm")

                    // Setup GATT server to communicate PSM
                    setupGattServer()

                    callback?.onPsmReady(psm)

                    // Start listening for L2CAP connections in background
                    startL2capListener()

                } catch (e: Exception) {
                    Log.e(TAG, "Error opening L2CAP channel", e)
                    callback?.onError("Failed to open L2CAP channel: ${e.message}")
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Initialization error", e)
            callback?.onError("Initialization failed: ${e.message}")
        }
    }

    /**
     * Start listening for L2CAP connections in background
     */
    private fun startL2capListener() {
        thread {
            try {
                Log.d(TAG, "Waiting for L2CAP connection on PSM: $psm")

                // Accept connection from receiver - this blocks until connection
                l2capSocket = serverSocket?.accept()
                l2capOutputStream = l2capSocket?.outputStream
                isL2capConnected = true

                Log.d(TAG, "L2CAP connection established! Socket is ready.")
                callback?.onL2capConnected()

            } catch (e: Exception) {
                Log.e(TAG, "Error accepting L2CAP connection", e)
                callback?.onError("Failed to accept L2CAP connection: ${e.message}")
            }
        }
    }

    /**
     * Setup GATT server to communicate PSM to receiver
     */
    private fun setupGattServer() {
        try {
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            }

            if (!hasPermission) {
                Log.e(TAG, "Missing permission for GATT server")
                return
            }

            gattServer = bluetoothManager?.openGattServer(context, gattServerCallback)

            // Create service with PSM characteristic
            val service = BluetoothGattService(
                SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY
            )

            val psmCharacteristic = BluetoothGattCharacteristic(
                CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )

            service.addCharacteristic(psmCharacteristic)
            gattServer?.addService(service)

            Log.d(TAG, "GATT server setup completed")
        } catch (e: Exception) {
            Log.e(TAG, "Error setting up GATT server", e)
            callback?.onError("Failed to setup GATT server: ${e.message}")
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            super.onConnectionStateChange(device, status, newState)
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.d(TAG, "GATT Client connected: ${device?.address}")
                connectedDevice = device

                callback?.onClientConnected(device!!)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.d(TAG, "GATT Client disconnected: ${device?.address}")
                connectedDevice = null
                // Close L2CAP connection when GATT disconnects
                closeL2capConnection()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice?, mtu: Int) {
            super.onMtuChanged(device, mtu)
            Log.d(TAG, "MTU changed to: $mtu bytes for device: ${device?.address}")
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice?,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic?
        ) {
            super.onCharacteristicReadRequest(device, requestId, offset, characteristic)

            if (characteristic?.uuid == CHARACTERISTIC_UUID) {
                Log.d(TAG, "PSM read request from ${device?.address}, current PSM: $psm")

                // Send PSM value as 4 bytes (Big Endian)
                val psmBytes = ByteBuffer.allocate(4).putInt(psm).array()
                Log.d(TAG, "Sending PSM bytes: [${psmBytes.joinToString(", ") { it.toString() }}]")

                val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                } else {
                    ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
                }

                if (hasPermission) {
                    gattServer?.sendResponse(
                        device,
                        requestId,
                        BluetoothGatt.GATT_SUCCESS,
                        offset,
                        psmBytes
                    )

                    Log.d(TAG, "PSM sent to receiver. L2CAP listener is waiting for connection on PSM: $psm")

                    // After PSM is sent, receiver will connect to L2CAP
                    // Wait a bit for L2CAP connection to establish, then send data
                    thread {
                        // Wait for L2CAP connection
                        var waitCount = 0
                        while (!isL2capConnected && waitCount < 10) {
                            Log.d(TAG, "- thread sleeping -")
                            Thread.sleep(1000)
                            waitCount++
                        }

                        if (isL2capConnected) {
                            Log.d(TAG, "L2CAP is connected, sending data now...")
                            sendDataViaL2cap()
                        } else {
                            Log.e(TAG, "L2CAP connection timeout")
                            callback?.onError("L2CAP connection not established")
                        }
                    }
                }
            }
        }
    }

    /**
     * Send data via the already established L2CAP connection
     */
    private fun sendDataViaL2cap() {
        if (!isL2capConnected || l2capOutputStream == null) {
            callback?.onError("L2CAP not connected")
            return
        }

        try {
            callback?.onDataSendStarted()
            Log.d(TAG, "Sending data via L2CAP socket...")

            // Send data in larger chunks for better performance with L2CAP
            val chunkSize = 65536 // 64KB chunks for optimal L2CAP throughput
            var offset = 0

            while (offset < dataToSend.size) {
                val end = minOf(offset + chunkSize, dataToSend.size)
                l2capOutputStream?.write(dataToSend, offset, end - offset)
                offset = end

                callback?.onDataSendProgress(offset, dataToSend.size)
                if (offset % (100 * 1024) == 0 || offset == dataToSend.size) {
                    Log.d(TAG, "Sent $offset/${dataToSend.size} bytes")
                }
            }

            l2capOutputStream?.flush()
            Log.d(TAG, "Data send completed: ${dataToSend.size} bytes. Socket remains open.")
            callback?.onDataSendCompleted(dataToSend.size)

        } catch (e: Exception) {
            Log.e(TAG, "Error sending data via L2CAP", e)
            callback?.onError("Failed to send data: ${e.message}")
            closeL2capConnection()
        }
    }

    /**
     * Close L2CAP connection
     */
    private fun closeL2capConnection() {
        try {
            isL2capConnected = false
            l2capOutputStream?.close()
            l2capOutputStream = null
            l2capSocket?.close()
            l2capSocket = null
            Log.d(TAG, "L2CAP connection closed")
        } catch (e: Exception) {
            Log.e(TAG, "Error closing L2CAP connection", e)
        }
    }

    /**
     * Start BLE advertising with the service UUID
     * The PSM value should be communicated to the receiver via GATT characteristic
     */
    fun startAdvertising() {
        try {
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
            } else {
                // On Android 11 and below, BLUETOOTH_ADMIN permission is needed
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
            }

            if (!hasPermission) {
                val permissionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    "BLUETOOTH_ADVERTISE"
                } else {
                    "BLUETOOTH_ADMIN"
                }
                callback?.onError("$permissionName permission not granted")
                return
            }

            advertiser = bluetoothAdapter?.bluetoothLeAdvertiser

            if (advertiser == null) {
                callback?.onError("BLE advertising not supported")
                return
            }

            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setConnectable(true)
                .setTimeout(0)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .build()

            val advertiseData = AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .addServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()

            val scanResponse = AdvertiseData.Builder()
                .setIncludeTxPowerLevel(true)
                .build()

            advertiser?.startAdvertising(settings, advertiseData, scanResponse, object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    Log.d(TAG, "Advertising started successfully")
                    callback?.onAdvertisingStarted()
                }

                override fun onStartFailure(errorCode: Int) {
                    Log.e(TAG, "Advertising failed with error code: $errorCode")
                    callback?.onAdvertisingFailed(errorCode)
                }
            })

        } catch (e: Exception) {
            Log.e(TAG, "Error starting advertising", e)
            callback?.onError("Failed to start advertising: ${e.message}")
        }
    }

    /**
     * Send data via L2CAP channel
     * This will block waiting for a receiver to connect
     */
    fun sendData(data: ByteArray) {
        if (serverSocket == null) {
            callback?.onError("Server socket not initialized")
            return
        }

        thread {
            var socket: BluetoothSocket? = null
            var outputStream: OutputStream? = null

            try {
                callback?.onDataSendStarted()
                Log.d(TAG, "Waiting for receiver to connect...")

                // Accept connection from receiver
                socket = serverSocket?.accept()
                Log.d(TAG, "Receiver connected!")

                outputStream = socket?.outputStream

                // Send data in chunks
                val chunkSize = 4096 // 4KB chunks for better performance
                var offset = 0

                while (offset < data.size) {
                    val end = minOf(offset + chunkSize, data.size)
                    outputStream?.write(data, offset, end - offset)
                    offset = end

                    callback?.onDataSendProgress(offset, data.size)
                    Log.d(TAG, "Sent $offset/${data.size} bytes")
                }

                outputStream?.flush()
                Log.d(TAG, "Data send completed: ${data.size} bytes")
                callback?.onDataSendCompleted(data.size)

            } catch (e: Exception) {
                Log.e(TAG, "Error sending data", e)
                callback?.onError("Failed to send data: ${e.message}")
            } finally {
                try {
                    outputStream?.close()
                    socket?.close()
                } catch (e: Exception) {
                    Log.e(TAG, "Error closing socket", e)
                }
            }
        }
    }

    /**
     * Stop advertising
     */
    fun stopAdvertising() {
        try {
            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE)
                == PackageManager.PERMISSION_GRANTED) {
                advertiser?.stopAdvertising(object : AdvertiseCallback() {})
                Log.d(TAG, "Advertising stopped")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping advertising", e)
        }
    }

    /**
     * Clean up resources
     */
    fun cleanup() {
        stopAdvertising()
        closeL2capConnection()

        try {
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            }

            if (hasPermission) {
                gattServer?.close()
                gattServer = null
            }

            serverSocket?.close()
            serverSocket = null
        } catch (e: Exception) {
            Log.e(TAG, "Error closing resources", e)
        }
    }

    /**
     * Get the PSM value for communication to receiver
     */
    fun getPsm(): Int = psm
}
