package edu.ucsd.sysnet.cluetoothscanner.service

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.util.Log
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class LocationService(private val context: Context) {
    
    private val fusedLocationClient: FusedLocationProviderClient = 
        LocationServices.getFusedLocationProviderClient(context)
    
    private val locationManager: LocationManager = 
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    
    private val _currentLocation = MutableStateFlow<Location?>(null)
    val currentLocation: StateFlow<Location?> = _currentLocation.asStateFlow()
    
    private var locationCallback: LocationCallback? = null
    private var isRequestingUpdates = false
    
    @SuppressLint("MissingPermission")
    fun startLocationUpdates() {
        if (isRequestingUpdates) {
            Log.w(TAG, "Location updates already started")
            return
        }
        
        if (!isLocationEnabled()) {
            Log.w(TAG, "Location services are disabled")
            return
        }
        
        Log.i(TAG, "Starting location updates...")
        
        val locationRequest = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            LOCATION_UPDATE_INTERVAL
        )
            .setMinUpdateIntervalMillis(LOCATION_UPDATE_INTERVAL)
            .setMaxUpdateDelayMillis(LOCATION_UPDATE_INTERVAL * 2)
            .setWaitForAccurateLocation(true)  // Wait for more accurate location
            .setMaxUpdateAgeMillis(LOCATION_UPDATE_INTERVAL)  // Ensure fresh locations
            .build()
        
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                // Use the most accurate location from the result
                val bestLocation = locationResult.locations.minByOrNull { it.accuracy }
                    ?: locationResult.lastLocation
                
                bestLocation?.let { location ->
                    // Only update if the new location is more accurate or significantly newer
                    val currentLoc = _currentLocation.value
                    if (currentLoc == null || 
                        location.accuracy < currentLoc.accuracy ||
                        (location.time - currentLoc.time) > LOCATION_UPDATE_INTERVAL) {
                        
                        _currentLocation.value = location
                        Log.d(TAG, "Location updated: ${location.latitude}, ${location.longitude}, accuracy: ${location.accuracy}m")
                    }
                }
            }
        }
        
        try {
            fusedLocationClient.requestLocationUpdates(
                locationRequest,
                locationCallback!!,
                Looper.getMainLooper()
            )
            isRequestingUpdates = true
            Log.i(TAG, "Location updates started")
            
            // Also get the last known location immediately
            getLastKnownLocationAsync()
            
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start location updates", e)
        }
    }
    
    fun stopLocationUpdates() {
        if (!isRequestingUpdates) {
            Log.w(TAG, "Location updates not started")
            return
        }
        
        locationCallback?.let { callback ->
            fusedLocationClient.removeLocationUpdates(callback)
            isRequestingUpdates = false
            Log.i(TAG, "Location updates stopped")
        }
    }
    
    @SuppressLint("MissingPermission")
    private fun getLastKnownLocationAsync() {
        fusedLocationClient.lastLocation
            .addOnSuccessListener { location ->
                location?.let {
                    // Only use last known location if we don't have a current one
                    // or if it's more accurate
                    val currentLoc = _currentLocation.value
                    if (currentLoc == null || it.accuracy < currentLoc.accuracy) {
                        _currentLocation.value = it
                        Log.d(TAG, "Last known location: ${it.latitude}, ${it.longitude}, accuracy: ${it.accuracy}m")
                    }
                }
            }
            .addOnFailureListener { exception ->
                Log.e(TAG, "Failed to get last known location", exception)
            }
    }
    
    fun getLastKnownLocation(): Location? {
        return _currentLocation.value
    }
    
    fun isLocationAvailable(): Boolean {
        return _currentLocation.value != null
    }
    
    fun getCurrentAccuracy(): Float? {
        return _currentLocation.value?.accuracy
    }
    
    fun isHighAccuracyLocation(): Boolean {
        val accuracy = getCurrentAccuracy()
        return accuracy != null && accuracy <= 10.0f // Consider high accuracy if <= 10 meters
    }
    
    fun isLocationEnabled(): Boolean {
        return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) || 
               locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
    
    fun forceRestartLocationUpdates() {
        Log.i(TAG, "Force restarting location updates")
        stopLocationUpdates()
        startLocationUpdates()
    }
    
    fun cleanup() {
        stopLocationUpdates()
    }
    
    companion object {
        private const val TAG = "LocationService"
        private const val LOCATION_UPDATE_INTERVAL = 2000L // 2 seconds for better precision
    }
}