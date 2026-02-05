package com.quanta.app.myapplication

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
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

    fun startScanning() {
        try {
            bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter

            if (bluetoothAdapter == null) {
                callback?.onError("Bluetooth not supported")
                return
            }

            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            } else {
                ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            }

            if (!hasPermission) {
                callback?.onError("Permissions not granted")
                return
            }

            bluetoothLeScanner = bluetoothAdapter?.bluetoothLeScanner
            val scanFilter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
            val scanSettings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

            bluetoothLeScanner?.startScan(listOf(scanFilter), scanSettings, scanCallback)
            callback?.onScanStarted()
        } catch (e: Exception) {
            callback?.onError("Failed to start scan: ${e.message}")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result?.device?.let { device ->
                callback?.onDeviceFound(device)
                targetDevice = device
            }
        }
    }

    fun stopScanning() {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
            bluetoothLeScanner?.stopScan(scanCallback)
        }
    }

    fun connectToDevice(device: BluetoothDevice) {
        stopScanning()
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH
        if (ActivityCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.d(TAG, "GATT Connected. Step 1: Requesting High Priority & MTU...")
                gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                gatt?.requestMtu(517)
                callback?.onDeviceConnected(gatt?.device!!)
                gatt?.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                cleanup()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d(TAG, "Step 2: Services discovered. Reading current PHY...")
                gatt?.readPhy() // Triggers onPhyRead
            }
        }

        @SuppressLint("MissingPermission")
        override fun onPhyRead(gatt: BluetoothGatt?, txPhy: Int, rxPhy: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d(TAG, "Current PHY: TX=$txPhy, RX=$rxPhy. Step 3: Requesting 2M PHY preference...")
                // Requesting 2M PHY
                gatt?.setPreferredPhy(
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_OPTION_NO_PREFERRED
                ) // Triggers onPhyUpdate
            }
        }

        @SuppressLint("MissingPermission")
        override fun onPhyUpdate(gatt: BluetoothGatt?, txPhy: Int, rxPhy: Int, status: Int) {
            Log.d(TAG, "PHY Updated: TX=$txPhy, RX=$rxPhy (Status: $status). Step 4: Reading PSM Characteristic...")

            // Now that PHY is settled, read the PSM characteristic
            val service = gatt?.getService(SERVICE_UUID)
            val characteristic = service?.getCharacteristic(CHARACTERISTIC_UUID)

            if (characteristic != null) {
                gatt?.readCharacteristic(characteristic)
            } else {
                Log.e(TAG, "PSM characteristic not found")
                callback?.onError("PSM characteristic not found")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicRead(gatt: BluetoothGatt?, characteristic: BluetoothGattCharacteristic?, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic?.uuid == CHARACTERISTIC_UUID) {
                val psmBytes = characteristic.value
                if (psmBytes != null && psmBytes.size >= 4) {
                    psm = java.nio.ByteBuffer.wrap(psmBytes).int
                    Log.d(TAG, "PSM Received: $psm. Starting L2CAP connection...")
                    callback?.onPsmReceived(psm)
                    gatt?.device?.let { receiveData(it, psm) }
                }
            }
        }
    }

    fun receiveData(device: BluetoothDevice, psm: Int) {
        Thread {
            var socket: BluetoothSocket? = null
            var inputStream: InputStream? = null
            try {
                // Short sleep to ensure GATT state is fully synchronized with Controller
                Thread.sleep(500)

                callback?.onDataReceiveStarted()
                socket = device.createInsecureL2capChannel(psm)
                socket.connect()

                inputStream = socket.inputStream
                val outputStream = ByteArrayOutputStream()
                val buffer = ByteArray(32768)
                var bytesRead: Int

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    if (bytesRead > 0) {
                        outputStream.write(buffer, 0, bytesRead)
                        callback?.onDataReceiveProgress(outputStream.size())
                    }
                }

                callback?.onDataReceiveCompleted(outputStream.toByteArray())
            } catch (e: Exception) {
                Log.e(TAG, "L2CAP Error: ${e.message}")
                callback?.onError("L2CAP Error: ${e.message}")
            } finally {
                inputStream?.close()
                socket?.close()
            }
        }.start()
    }

    fun cleanup() {
        stopScanning()
        @SuppressLint("MissingPermission")
        bluetoothGatt?.close()
        bluetoothGatt = null
    }
}