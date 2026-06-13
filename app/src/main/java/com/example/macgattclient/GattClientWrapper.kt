package com.example.macgattclient

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import java.util.UUID

@SuppressLint("MissingPermission")
class GattClientWrapper(
    private val context: Context,
    private val onDataReceived: (String) -> Unit,
    private val onStatusChanged: (String) -> Unit,
    private val onWriteSuccess: (String, String) -> Unit
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private var scanner: BluetoothLeScanner? = null
    private var gattServerConnection: BluetoothGatt? = null

    // UUIDs matching Xcode
    private val serviceUUID = UUID.fromString("12345678-1234-5678-1234-56789ABCDEFA")
    private val sensorCharUUID = UUID.fromString("12345678-1234-5678-1234-56789ABCDEF1")
    private val gpsCharUUID = UUID.fromString("12345678-1234-5678-1234-56789ABCDEF2")
    private val radioCharUUID = UUID.fromString("12345678-1234-5678-1234-56789ABCDEF3")
    
    // Client Characteristic Configuration Descriptor (CCCD) required to enable notifications natively
    private val cccdUUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Track last written values to pass to callback on successful write to avoid read-back issues
    private var lastWrittenGps: String? = null
    private var lastWrittenRadio: String? = null

    init {
        scanner = adapter?.bluetoothLeScanner
    }

    fun isConnected(): Boolean {
        return gattServerConnection != null
    }

    fun startClientPipeline() {
        if (adapter == null || !adapter.isEnabled) {
            onStatusChanged("Error: Bluetooth is turned off.")
            return
        }

        stopClientPipeline()

        onStatusChanged("Scanning for Mac GATT Server...")
        Log.d("GattClientWrapper", "Starting wildcard BLE Scan...")

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner?.startScan(null, settings, scanCallback)
    }

    fun writeGpsLocation(destination: String) {
        val gatt = gattServerConnection ?: return
        val service = gatt.getService(serviceUUID)
        if (service == null) {
            Log.e("GattClientWrapper", "GPS service not found.")
            return
        }
        val characteristic = service.getCharacteristic(gpsCharUUID)
        if (characteristic == null) {
            Log.e("GattClientWrapper", "GPS characteristic not found.")
            return
        }
        
        Log.d("GattClientWrapper", "Writing GPS destination: $destination")
        lastWrittenGps = destination
        val data = destination.toByteArray(Charsets.UTF_8)
        writeCharacteristicData(gatt, characteristic, data)
    }

    fun writeRadioFrequency(frequency: String) {
        val gatt = gattServerConnection ?: return
        val service = gatt.getService(serviceUUID)
        if (service == null) {
            Log.e("GattClientWrapper", "Radio service not found.")
            return
        }
        val characteristic = service.getCharacteristic(radioCharUUID)
        if (characteristic == null) {
            Log.e("GattClientWrapper", "Radio characteristic not found.")
            return
        }
        
        Log.d("GattClientWrapper", "Writing Radio frequency: $frequency")
        lastWrittenRadio = frequency
        val data = frequency.toByteArray(Charsets.UTF_8)
        writeCharacteristicData(gatt, characteristic, data)
    }

    private fun writeCharacteristicData(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        data: ByteArray
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(characteristic, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = data
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            super.onScanResult(callbackType, result)
            
            val record = result.scanRecord
            val serviceUuids = record?.serviceUuids
            if (serviceUuids != null && serviceUuids.contains(ParcelUuid(serviceUUID))) {
                onStatusChanged("Mac found! Connecting...")
                Log.d("GattClientWrapper", "Mac found! Device address: ${result.device.address}. Stopping scan.")
                scanner?.stopScan(this)
                
                // 250ms delay to allow the BLE state to stabilize
                Handler(Looper.getMainLooper()).postDelayed({
                    Log.d("GattClientWrapper", "Initiating connectGatt to device.")
                    gattServerConnection = result.device.connectGatt(
                        context, 
                        false, 
                        gattCallback, 
                        BluetoothDevice.TRANSPORT_LE
                    )
                }, 250)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e("GattClientWrapper", "Scan failed with error code: $errorCode")
            onStatusChanged("Scan failed: $errorCode")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onStatusChanged("Connection failed ($status). Retrying...")
                gatt.close()
                if (gattServerConnection == gatt) gattServerConnection = null
                return
            }

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                onStatusChanged("Connected! Stabilizing link...")
                
                // Give Android's radio 600ms to stabilize, then discover services
                Handler(Looper.getMainLooper()).postDelayed({
                    val success = gatt.discoverServices()
                    if (!success) onStatusChanged("Error: Service discovery failed.")
                }, 600)
                
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                onStatusChanged("Disconnected from Mac.")
                gatt.close()
                if (gattServerConnection == gatt) gattServerConnection = null
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val service = gatt.getService(serviceUUID)
                
                if (service == null) {
                    val foundUuids = gatt.services.joinToString { it.uuid.toString().take(8) }
                    Log.e("GattClientWrapper", "Service missing. Found: $foundUuids")
                    onStatusChanged("Error: Target service not found.")
                    return
                }

                val characteristic = service.getCharacteristic(sensorCharUUID)
                if (characteristic == null) {
                    onStatusChanged("Error: Telemetry char not found.")
                    return
                }

                onStatusChanged("Services Found! Expanding payload size...")
                
                // request the larger MTU payload size
                gatt.requestMtu(128)
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            super.onMtuChanged(gatt, mtu, status)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                onStatusChanged("Dashboard Linked & Subscribed")
                
                val service = gatt.getService(serviceUUID)
                val characteristic = service?.getCharacteristic(sensorCharUUID) ?: return
                
                gatt.setCharacteristicNotification(characteristic, true)

                val descriptor = characteristic.getDescriptor(cccdUUID)
                if (descriptor != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(descriptor)
                    }
                }
            } else {
                onStatusChanged("Warning: MTU failed ($status)")
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            val stringData = String(value, Charsets.UTF_8)
            Handler(Looper.getMainLooper()).post { onDataReceived(stringData) }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            val stringData = String(characteristic.value, Charsets.UTF_8)
            Handler(Looper.getMainLooper()).post { onDataReceived(stringData) }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (characteristic.uuid == gpsCharUUID) {
                    val valStr = lastWrittenGps ?: ""
                    Handler(Looper.getMainLooper()).post { onWriteSuccess("GPS", valStr) }
                } else if (characteristic.uuid == radioCharUUID) {
                    val valStr = lastWrittenRadio ?: ""
                    Handler(Looper.getMainLooper()).post { onWriteSuccess("RADIO", valStr) }
                }
            }
        }
    }

    fun stopClientPipeline() {
        Log.d("GattClientWrapper", "Stopping client pipeline...")
        scanner?.stopScan(scanCallback)
        gattServerConnection?.let { gatt ->
            gatt.disconnect()
            gatt.close()
        }
        gattServerConnection = null
        onStatusChanged("Disconnected")
    }
}
