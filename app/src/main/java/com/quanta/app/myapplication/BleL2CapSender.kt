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
    private var psm: Int = -1
    private val dataToSend = ByteArray(1024 * 512) { (it % 256).toByte() } // 512KB Test Data

    interface SenderCallback {
        fun onPsmReady(psm: Int); fun onAdvertisingStarted(); fun onAdvertisingFailed(errorCode: Int)
        fun onClientConnected(device: BluetoothDevice); fun onL2capConnected()
        fun onDataSendStarted(); fun onDataSendProgress(bytesSent: Int, totalBytes: Int)
        fun onDataSendCompleted(totalBytes: Int); fun onError(error: String)
    }

    private var callback: SenderCallback? = null
    fun setCallback(callback: SenderCallback) { this.callback = callback }

    fun initialize() {
        bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager?.adapter

        thread {
            try {
                // 1. Listen for L2CAP first
                serverSocket = bluetoothAdapter?.listenUsingInsecureL2capChannel()
                psm = serverSocket?.psm ?: -1
                Log.d(TAG, "L2CAP Socket open on PSM: $psm. Starting Listener...")

                // 2. Start the accept() loop BEFORE notifying GATT
                startL2capListener()

                // 3. Setup GATT and notify UI
                setupGattServer()
                callback?.onPsmReady(psm)

            } catch (e: Exception) {
                Log.e(TAG, "Initialization failed: ${e.message}")
                callback?.onError("Init failed: ${e.message}")
            }
        }
    }

    private fun startL2capListener() {
        thread {
            while (true) {
                try {
                    Log.d(TAG, "Waiting for L2CAP connection (accepting)...")
                    val socket = serverSocket?.accept() ?: break
                    Log.d(TAG, "L2CAP Connection Accepted!")
                    callback?.onL2capConnected()
                    sendDataViaL2cap(socket)
                } catch (e: Exception) {
                    Log.e(TAG, "Accept loop error: ${e.message}")
                    break
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupGattServer() {
        gattServer = bluetoothManager?.openGattServer(context, gattServerCallback)
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val psmChar = BluetoothGattCharacteristic(CHARACTERISTIC_UUID, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ)
        service.addCharacteristic(psmChar)
        gattServer?.addService(service)
        Log.d(TAG, "GATT Server ready with PSM $psm")
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.d(TAG, "GATT Client connected: ${device?.address}")
                callback?.onClientConnected(device!!)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(device: BluetoothDevice?, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic?) {
            if (characteristic?.uuid == CHARACTERISTIC_UUID) {
                val psmBytes = ByteBuffer.allocate(4).putInt(psm).array()
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, psmBytes)
                Log.d(TAG, "PSM sent via GATT to client.")
            }
        }
    }

    private fun sendDataViaL2cap(socket: BluetoothSocket) {
        thread {
            try {
                callback?.onDataSendStarted()
                val os = socket.outputStream
                val chunkSize = 32768 // 32KB write chunks
                var offset = 0

                Log.d(TAG, "Streaming data...")
                while (offset < dataToSend.size) {
                    val length = minOf(chunkSize, dataToSend.size - offset)
                    os.write(dataToSend, offset, length)
                    offset += length
                    callback?.onDataSendProgress(offset, dataToSend.size)
                }
                os.flush()
                Log.d(TAG, "All data written to stream.")
                callback?.onDataSendCompleted(dataToSend.size)
            } catch (e: Exception) {
                Log.e(TAG, "Send failed: ${e.message}")
                callback?.onError("Send failed: ${e.message}")
            } finally {
                // Wait slightly for the hardware buffer to clear before closing the socket
                Thread.sleep(1000)
                socket.close()
            }
        }
    }

    fun startAdvertising() {
        advertiser = bluetoothAdapter?.bluetoothLeAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID)).build()

        @SuppressLint("MissingPermission")
        advertiser?.startAdvertising(settings, data, object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.d(TAG, "Advertising successfully started.")
                callback?.onAdvertisingStarted()
            }
            override fun onStartFailure(errorCode: Int) {
                callback?.onAdvertisingFailed(errorCode)
            }
        })
    }

    fun cleanup() {
        @SuppressLint("MissingPermission")
        advertiser?.stopAdvertising(object : AdvertiseCallback() {})
        gattServer?.close()
        serverSocket?.close()
    }
}