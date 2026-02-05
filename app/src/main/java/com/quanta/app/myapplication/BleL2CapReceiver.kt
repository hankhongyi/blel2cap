package com.quanta.app.myapplication

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.app.ActivityCompat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID

class BleL2CapReceiver(private val context: Context) {

    companion object {
        private const val TAG = "BleL2CapReceiver"
        val SERVICE_UUID: UUID = UUID.fromString("0000feed-0000-1000-8000-00805f9b34fb")
        val CHARACTERISTIC_UUID: UUID = UUID.fromString("0000beef-0000-1000-8000-00805f9b34fb")
    }

    private var bluetoothManager: BluetoothManager? = null
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothLeScanner: BluetoothLeScanner? = null
    var targetDevice: BluetoothDevice? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var psm: Int = -1

    interface ReceiverCallback {
        fun onScanStarted()
        fun onDeviceFound(device: BluetoothDevice)
        fun onDeviceConnected(device: BluetoothDevice)
        fun onPsmReceived(psm: Int)
        fun onDataReceiveStarted()
        fun onDataReceiveProgress(bytesReceived: Int)
        fun onDataReceiveCompleted(data: ByteArray)
        fun onError(error: String)
    }

    private var callback: ReceiverCallback? = null

    fun setCallback(callback: ReceiverCallback) {
        this.callback = callback
    }

    /**
     * Start scanning for BLE devices advertising the service
     */
    fun startScanning() {
        try {
            bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter

            if (bluetoothAdapter == null) {
                callback?.onError("Bluetooth not supported")
                return
            }

            // Check permissions based on Android version
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12+ (SDK 31+)
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            } else {
                // Android 11 and below (SDK 30 and below)
                ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            }

            if (!hasPermission) {
                val permissionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    "BLUETOOTH_SCAN"
                } else {
                    "ACCESS_FINE_LOCATION"
                }
                callback?.onError("$permissionName permission not granted")
                return
            }

            bluetoothLeScanner = bluetoothAdapter?.bluetoothLeScanner

            val scanFilter = ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()

            val scanSettings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()

            bluetoothLeScanner?.startScan(listOf(scanFilter), scanSettings, scanCallback)
            Log.d(TAG, "Started scanning for devices")
            callback?.onScanStarted()

        } catch (e: Exception) {
            Log.e(TAG, "Error starting scan", e)
            callback?.onError("Failed to start scan: ${e.message}")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result?.device?.let { device ->
                Log.d(TAG, "Found device: ${device.address}")
                callback?.onDeviceFound(device)
                targetDevice = device
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan failed with error code: $errorCode")
            callback?.onError("Scan failed with error code: $errorCode")
        }
    }

    /**
     * Stop scanning for devices
     */
    fun stopScanning() {
        try {
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            } else {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            }

            if (hasPermission) {
                bluetoothLeScanner?.stopScan(scanCallback)
                Log.d(TAG, "Stopped scanning")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping scan", e)
        }
    }

    /**
     * Connect to a device and retrieve PSM value via GATT
     * In a real implementation, the sender would write the PSM to a GATT characteristic
     */
    fun connectToDevice(device: BluetoothDevice) {
        try {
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

            targetDevice = device
            stopScanning()

            Log.d(TAG, "Connecting to device: ${device.address}")
            bluetoothGatt = device.connectGatt(context, false, gattCallback)

        } catch (e: Exception) {
            Log.e(TAG, "Error connecting to device", e)
            callback?.onError("Failed to connect: ${e.message}")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.d(TAG, "GATT Connected. Requesting High Priority & MTU...")
                gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                gatt?.requestMtu(517)
                Log.d(TAG, "Connected to GATT server")
                callback?.onDeviceConnected(gatt?.device!!)

                // Discover services immediately
                gatt?.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.d(TAG, "Disconnected from GATT server")
                cleanup()
            }
        }


        override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d(TAG, "Services discovered")

                // Find the service and read PSM from characteristic
                val service = gatt?.getService(SERVICE_UUID)
                val characteristic = service?.getCharacteristic(CHARACTERISTIC_UUID)

                if (characteristic != null) {
                    Log.d(TAG, "Found PSM characteristic, reading...")
                    val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    } else {
                        ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
                    }

                    if (hasPermission) {
                        gatt?.readCharacteristic(characteristic)
                    }
                } else {
                    Log.e(TAG, "PSM characteristic not found")
                    callback?.onError("PSM characteristic not found")
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic?.uuid == CHARACTERISTIC_UUID) {
                // Read PSM value from characteristic
                val psmBytes = characteristic.value
                Log.d(TAG, "Raw PSM bytes received: [${psmBytes?.joinToString(", ") { it.toString() }}]")

                if (psmBytes != null && psmBytes.size >= 4) {
                    psm = java.nio.ByteBuffer.wrap(psmBytes).int
                    Log.d(TAG, "Received PSM: $psm")
                    callback?.onPsmReceived(psm)

                    // Automatically start receiving data
                    gatt?.device?.let { device ->
                        Log.d(TAG, "Starting data receive with PSM: $psm")
                        receiveData(device, psm)
                    }
                } else {
                    Log.e(TAG, "PSM bytes are null or insufficient size: ${psmBytes?.size}")
                    callback?.onError("Invalid PSM data received")
                }
            } else {
                Log.e(TAG, "onCharacteristicRead failed with status: $status")
            }
        }
    }

    /**
     * Set PSM manually (if communicated through other means)
     */
    fun setPsm(psm: Int) {
        this.psm = psm
        callback?.onPsmReceived(psm)
    }

    /**
     * Receive data via L2CAP channel
     */
    fun receiveData(device: BluetoothDevice, psm: Int) {
        this.psm = psm
        this.targetDevice = device

        if (psm == -1) {
            callback?.onError("Invalid PSM value")
            return
        }

        Thread {
            var socket: BluetoothSocket? = null
            var inputStream: InputStream? = null

            try {
                val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                } else {
                    ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
                }

                if (!hasPermission) {
                    val permissionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        "BLUETOOTH_CONNECT"
                    } else {
                        "BLUETOOTH"
                    }
                    callback?.onError("$permissionName permission not granted")
                    return@Thread
                }

                callback?.onDataReceiveStarted()
                Log.d(TAG, "Connecting to L2CAP channel with PSM: $psm on device: ${device.address}")

                // Connect to L2CAP channel
                socket = device.createInsecureL2capChannel(psm)
                socket.connect()

                inputStream = socket.inputStream
                // FIX: Use ByteArrayOutputStream instead of MutableList<Byte>
                val outputStream = ByteArrayOutputStream()
                val buffer = ByteArray(32768) // 32KB buffer
                var bytesRead: Int

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    if (bytesRead > 0) {
                        // FAST: No boxing, no byte-by-byte loops
                        outputStream.write(buffer, 0, bytesRead)
                        callback?.onDataReceiveProgress(outputStream.size())
                    }
                }

//                Log.d(TAG, "Connected to L2CAP channel, starting to read data...")
//                inputStream = socket.inputStream
//
//                // Read data with larger buffer for better L2CAP performance
//                val buffer = ByteArray(65536) // 64KB buffer to match sender chunk size
//                val receivedData = mutableListOf<Byte>()
//                var bytesRead: Int
//                var totalBytesRead = 0
//
//                // Keep reading until we get -1 (end of stream)
//                while (true) {
//                    bytesRead = inputStream.read(buffer)
//
//                    if (bytesRead == -1) {
//                        Log.d(TAG, "End of stream reached")
//                        break
//                    }
//
//                    if (bytesRead > 0) {
//                        for (i in 0 until bytesRead) {
//                            receivedData.add(buffer[i])
//                        }
//                        totalBytesRead += bytesRead
//                        callback?.onDataReceiveProgress(receivedData.size)
//                        if (totalBytesRead % (100 * 1024) == 0 || bytesRead < buffer.size) {
//                            Log.d(TAG, "Read $bytesRead bytes, total: ${receivedData.size} bytes so far")
//                        }
//                    }
//                }
//
//                val finalData = receivedData.toByteArray()
//                Log.d(TAG, "Data receive completed: ${finalData.size} bytes")
//                callback?.onDataReceiveCompleted(finalData)

            } catch (e: Exception) {
                Log.e(TAG, "Error receiving data", e)
                callback?.onError("Failed to receive data: ${e.message}")
            } finally {
                try {
                    inputStream?.close()
                    socket?.close()
                } catch (e: Exception) {
                    Log.e(TAG, "Error closing socket", e)
                }
            }
        }.start()
    }

    /**
     * Clean up resources
     */
    fun cleanup() {
        stopScanning()
        try {
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            }

            if (hasPermission) {
                bluetoothGatt?.close()
                bluetoothGatt = null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error closing GATT", e)
        }
    }
}
