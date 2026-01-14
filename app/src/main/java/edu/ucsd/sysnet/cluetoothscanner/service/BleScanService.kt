package edu.ucsd.sysnet.cluetoothscanner.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.util.Log
import edu.ucsd.sysnet.cluetoothscanner.ble.BleParser
import edu.ucsd.sysnet.cluetoothscanner.data.BleRecord
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.CompletableDeferred
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class BleScanService(
    private val context: Context,
    private val locationService: LocationService
) {
    
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothLeScanner: BluetoothLeScanner? = null
    private var isScanning = false
    
    private val scanResults = Channel<BleRecord>(Channel.UNLIMITED)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopSignal: CompletableDeferred<Unit>? = null
    private var scanRestartRunnable: Runnable? = null
    
    val scanFlow: Flow<BleRecord> = scanResults.receiveAsFlow()
    
    init {
        initializeBluetooth()
    }
    
    private fun initializeBluetooth() {
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
        bluetoothLeScanner = bluetoothAdapter?.bluetoothLeScanner
    }
    
    @SuppressLint("MissingPermission")
    fun startScanning(): Boolean {
        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
            Log.w(TAG, "Bluetooth is not available or not enabled")
            return false
        }
        
        if (isScanning) {
            Log.w(TAG, "Already scanning")
            return true
        }
        
        bluetoothLeScanner?.let { scanner ->
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .build()
            
            try {
                scanner.startScan(null, settings, scanCallback)
                isScanning = true
                Log.i(TAG, "BLE scan started")
                schedulePeriodicScanRestart()
                return true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start BLE scan", e)
                return false
            }
        }
        
        return false
    }
    
    @SuppressLint("MissingPermission")
    fun stopScanning() {
        if (!isScanning) {
            Log.w(TAG, "Not currently scanning")
            return
        }
        
        bluetoothLeScanner?.stopScan(scanCallback)
        isScanning = false
        cancelPeriodicScanRestart()
        Log.i(TAG, "BLE scan stopped")
    }
    
    @SuppressLint("MissingPermission")
    suspend fun stopScanningAndWait() {
        if (!isScanning) {
            Log.w(TAG, "Not currently scanning")
            return
        }
        
        // Create a signal to wait for all pending callbacks to complete
        stopSignal = CompletableDeferred()
        
        bluetoothLeScanner?.stopScan(scanCallback)
        isScanning = false
        cancelPeriodicScanRestart()
        Log.i(TAG, "BLE scan stopped, waiting for pending callbacks...")
        
        // Post a final task to the main handler to ensure all scan callbacks are processed
        mainHandler.post {
            stopSignal?.complete(Unit)
        }
        
        // Wait for the signal to complete
        stopSignal?.await()
        stopSignal = null
        Log.i(TAG, "All BLE scan callbacks processed")
    }
    
    fun isScanning(): Boolean = isScanning
    
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result?.let { scanResult ->
                processScannedDevice(scanResult)
            }
        }
        
        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { scanResult ->
                processScannedDevice(scanResult)
            }
        }
        
        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "BLE scan failed with error code: $errorCode")
            isScanning = false
        }
    }
    
    private fun processScannedDevice(scanResult: ScanResult) {
        try {
            val device = scanResult.device
            val mac = device.address
            val rssi = scanResult.rssi
            val timestamp = Instant.now().atOffset(ZoneOffset.UTC)
                .format(DateTimeFormatter.ISO_INSTANT)
            
            val location = locationService.getLastKnownLocation()
            
            val advertisementData = scanResult.scanRecord?.bytes ?: byteArrayOf()
            
            val bleRecord = BleRecord(
                mac = mac,
                rssi = rssi,
                timestamp = timestamp,
                lat = location?.latitude,
                lon = location?.longitude,
                accuracy = location?.accuracy,
                raw = advertisementData
            )
            
            // Send to channel in a non-blocking way
            scanResults.trySend(bleRecord)
            
        } catch (e: Exception) {
            Log.e(TAG, "Error processing scanned device", e)
        }
    }
    
    @SuppressLint("MissingPermission")
    private fun schedulePeriodicScanRestart() {
        cancelPeriodicScanRestart()
        
        scanRestartRunnable = Runnable {
            if (isScanning && bluetoothLeScanner != null) {
                Log.i(TAG, "Restarting BLE scan to avoid Android timeout")
                try {
                    // Stop current scan
                    bluetoothLeScanner?.stopScan(scanCallback)
                    
                    // Restart scan immediately
                    val settings = ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                        .build()
                    bluetoothLeScanner?.startScan(null, settings, scanCallback)
                    
                    // Schedule next restart
                    schedulePeriodicScanRestart()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to restart BLE scan", e)
                    isScanning = false
                }
            }
        }
        
        // Schedule restart in 1 minute
        mainHandler.postDelayed(scanRestartRunnable!!, 60 * 1000)
    }
    
    private fun cancelPeriodicScanRestart() {
        scanRestartRunnable?.let { runnable ->
            mainHandler.removeCallbacks(runnable)
            scanRestartRunnable = null
        }
    }
    
    fun cleanup() {
        stopScanning()
        scanResults.close()
    }
    
    companion object {
        private const val TAG = "BleScanService"
    }
}