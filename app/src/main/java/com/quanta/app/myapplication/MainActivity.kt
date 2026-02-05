package com.quanta.app.myapplication

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import com.quanta.app.myapplication.ui.theme.BleL2CAPTheme

class MainActivity : ComponentActivity() {

    private val TAG = "MainActivity"
    private lateinit var sender: BleL2CapSender
    private lateinit var receiver: BleL2CapReceiver

    // Permission launcher
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        var count = 0
        permissions.entries.forEach {
            count++
            Log.d(TAG, "${it.key} = ${it.value}")
        }
        if (count == permissions.size) {
            Log.d(TAG, "All permissions processed")
            //initializeSender()
            initializeReceiver()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BleL2CAPTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    Greeting(
                        name = "BLE L2CAP Example",
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }

        // Request necessary permissions
        requestBluetoothPermissions()
    }

    private fun requestBluetoothPermissions() {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ (SDK 31+)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            // Android 11 and below (SDK 30 and below)
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val permissionsToRequest = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (permissionsToRequest.isNotEmpty()) {
            Log.d(TAG, "Requesting permissions: ${permissionsToRequest.joinToString()}")
            requestPermissionLauncher.launch(permissionsToRequest.toTypedArray())
        } else {
            Log.d(TAG, "All permissions already granted")
            //initializeSender()
            initializeReceiver()
        }
    }

    /**
     * Initialize and start sender
     * Call this on the device that will send data
     */
    private fun initializeSender() {
        sender = BleL2CapSender(this)

        sender.setCallback(object : BleL2CapSender.SenderCallback {
            override fun onPsmReady(psm: Int) {
                Log.d(TAG, "PSM ready: $psm")
                // PSM is now available, start advertising
                sender.startAdvertising()
            }

            override fun onAdvertisingStarted() {
                Log.d(TAG, "Advertising started successfully")
                // Now waiting for receiver to connect
            }

            override fun onAdvertisingFailed(errorCode: Int) {
                Log.e(TAG, "Advertising failed: $errorCode")
            }

            override fun onClientConnected(device: BluetoothDevice) {
                Log.d(TAG, "Client connected: ${device.address}")
                // L2CAP connection will be established automatically
            }

            override fun onL2capConnected() {
                Log.d(TAG, "L2CAP connection established, ready to send data")
            }

            override fun onDataSendStarted() {
                Log.d(TAG, "Data send started")
            }

            override fun onDataSendProgress(bytesSent: Int, totalBytes: Int) {
                Log.d(TAG, "Progress: $bytesSent / $totalBytes bytes")
            }

            override fun onDataSendCompleted(totalBytes: Int) {
                Log.d(TAG, "Data send completed: $totalBytes bytes")
                // Socket remains open, don't cleanup yet
            }

            override fun onError(error: String) {
                Log.e(TAG, "Sender error: $error")
            }
        })

        sender.initialize()
    }

    /**
     * Initialize and start receiver
     * Call this on the device that will receive data
     */
    private fun initializeReceiver() {
        receiver = BleL2CapReceiver(this)

        receiver.setCallback(object : BleL2CapReceiver.ReceiverCallback {
            override fun onScanStarted() {
                Log.d(TAG, "Scan started")
            }

            override fun onDeviceFound(device: BluetoothDevice) {
                Log.d(TAG, "Device found: ${device.address}")
                // Connect to the first device found
                receiver.connectToDevice(device)
            }

            override fun onDeviceConnected(device: BluetoothDevice) {
                Log.d(TAG, "Connected to device: ${device.address}")
                // Services will be discovered automatically
            }

            override fun onPsmReceived(psm: Int) {
                Log.d(TAG, "PSM received: $psm")
                // L2CAP connection will start automatically
            }

            override fun onDataReceiveStarted() {
                Log.d(TAG, "Data receive started")
            }

            override fun onDataReceiveProgress(bytesReceived: Int) {
                Log.d(TAG, "Received: $bytesReceived bytes")
            }

            override fun onDataReceiveCompleted(data: ByteArray) {
                Log.d(TAG, "Data receive completed: ${data.size} bytes")
                // Process received data
                receiver.cleanup()
            }

            override fun onError(error: String) {
                Log.e(TAG, "Receiver error: $error")
            }
        })

        // Start scanning for sender
        receiver.startScanning()

        // Alternative: if PSM is known (communicated via other means), use it directly
        // receiver.setPsm(knownPsm)
        // receiver.receiveData(knownDevice, knownPsm)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::sender.isInitialized) {
            sender.cleanup()
        }
        if (::receiver.isInitialized) {
            receiver.cleanup()
        }
    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(
        text = "Hello $name!",
        modifier = modifier
    )
}

@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    BleL2CAPTheme {
        Greeting("Android")
    }
}