package edu.ucsd.sysnet.cluetoothscanner

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import edu.ucsd.sysnet.cluetoothscanner.service.BleScanService
import edu.ucsd.sysnet.cluetoothscanner.service.LocationService
import edu.ucsd.sysnet.cluetoothscanner.service.StorageService
import edu.ucsd.sysnet.cluetoothscanner.service.UploadService
import edu.ucsd.sysnet.cluetoothscanner.ui.ScanViewModel
import edu.ucsd.sysnet.cluetoothscanner.ui.screen.DeviceDetailsBottomSheet
import edu.ucsd.sysnet.cluetoothscanner.ui.screen.MainScreen
import edu.ucsd.sysnet.cluetoothscanner.ui.screen.UploadStatusScreen
import edu.ucsd.sysnet.cluetoothscanner.ui.theme.CluetoothScannerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MainActivity : ComponentActivity() {
    
    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        bluetoothManager?.adapter
    }
    
    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            Log.i(TAG, "Bluetooth enabled")
        } else {
            Log.w(TAG, "Bluetooth not enabled")
        }
    }
    
    private var permissionCallback: ((Boolean) -> Unit)? = null
    
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.all { it.value }
        Log.i(TAG, "Permissions result: $permissions")
        if (allGranted) {
            Log.i(TAG, "All permissions granted")
        } else {
            Log.w(TAG, "Some permissions denied")
        }
        permissionCallback?.invoke(allGranted)
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        
        // Keep screen on while app is active
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        
        setContent {
            CluetoothScannerTheme {
                CluetoothApp()
            }
        }
    }
    
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun CluetoothApp() {
        val context = LocalContext.current
        val navController = rememberNavController()
        
        val requiredPermissions = remember {
            buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(Manifest.permission.BLUETOOTH_SCAN)
                    add(Manifest.permission.BLUETOOTH_ADVERTISE)
                } else {
                    add(Manifest.permission.BLUETOOTH)
                    add(Manifest.permission.BLUETOOTH_ADMIN)
                }
            }
        }
        
        var allPermissionsGranted by remember { mutableStateOf(false) }
        var showPermissionRationale by remember { mutableStateOf(false) }
        
        val serviceScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
        val locationService = remember { LocationService(context) }
        val bleScanService = remember { BleScanService(context, locationService) }
        val uploadService = remember { UploadService(context) }
        val storageService = remember { StorageService(context, serviceScope, uploadService) }
        
        val scanViewModel: ScanViewModel = viewModel {
            ScanViewModel(bleScanService, locationService, storageService, uploadService)
        }
        
        LaunchedEffect(Unit) {
            val hasAllPermissions = requiredPermissions.all { permission ->
                ContextCompat.checkSelfPermission(context, permission) == PermissionChecker.PERMISSION_GRANTED
            }
            allPermissionsGranted = hasAllPermissions
            
            if (!hasAllPermissions) {
                permissionCallback = { granted ->
                    allPermissionsGranted = granted
                    if (granted) {
                        checkBluetoothAndStartScanning()
                        // Retry location updates immediately after permissions granted
                        scanViewModel.retryLocationUpdates()
                    }
                }
                permissionLauncher.launch(requiredPermissions.toTypedArray())
            } else {
                checkBluetoothAndStartScanning()
            }
        }
        
        val bottomSheetState = rememberModalBottomSheetState()
        var showBottomSheet by remember { mutableStateOf(false) }
        val selectedItem by scanViewModel.selectedItem.collectAsState()
        
        
        if (allPermissionsGranted) {
            NavHost(
                navController = navController,
                startDestination = "main"
            ) {
                composable("main") {
                    MainScreen(
                        viewModel = scanViewModel,
                        onNavigateToUpload = {
                            navController.navigate("upload")
                        },
                        onShowBottomSheet = {
                            showBottomSheet = true
                        }
                    )
                }
                
                composable("upload") {
                    UploadStatusScreen(
                        storageService = storageService,
                        uploadService = uploadService,
                        scanViewModel = scanViewModel,
                        onNavigateBack = {
                            navController.popBackStack()
                        }
                    )
                }
            }
            
            if (showBottomSheet && selectedItem != null) {
                ModalBottomSheet(
                    onDismissRequest = {
                        showBottomSheet = false
                        scanViewModel.clearSelection()
                    },
                    sheetState = bottomSheetState
                ) {
                    DeviceDetailsBottomSheet(
                        item = selectedItem!!,
                        onDismiss = {
                            showBottomSheet = false
                            scanViewModel.clearSelection()
                        }
                    )
                }
            }
        } else {
            PermissionScreen(
                requiredPermissions = requiredPermissions,
                onRequestPermissions = {
                    permissionCallback = { granted ->
                        allPermissionsGranted = granted
                        if (granted) {
                            checkBluetoothAndStartScanning()
                            // Retry location updates immediately after permissions granted
                            scanViewModel.retryLocationUpdates()
                        }
                    }
                    permissionLauncher.launch(requiredPermissions.toTypedArray())
                }
            )
        }
    }
    
    private fun checkBluetoothAndStartScanning() {
        if (bluetoothAdapter == null) {
            Log.e(TAG, "Bluetooth not supported")
            return
        }
        
        if (!bluetoothAdapter!!.isEnabled) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            enableBluetoothLauncher.launch(enableBtIntent)
        }
    }
    
    @Composable
    fun PermissionScreen(
        requiredPermissions: List<String>,
        onRequestPermissions: () -> Unit
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "Permissions Required",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
                
                Text(
                    text = "This app requires Bluetooth and Location permissions to scan for nearby devices.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 24.dp),
                    textAlign = TextAlign.Center
                )
                
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Text(
                            text = "Required permissions:",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        
                        requiredPermissions.forEach { permission ->
                            Text(
                                text = "• ${getPermissionDisplayName(permission)}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }
                }
                
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Grant Permissions")
                }
            }
        }
    }
    
    private fun getPermissionDisplayName(permission: String): String {
        return when (permission) {
            Manifest.permission.ACCESS_FINE_LOCATION -> "Precise Location"
            Manifest.permission.ACCESS_COARSE_LOCATION -> "Approximate Location"
            Manifest.permission.BLUETOOTH_SCAN -> "Bluetooth Scanning"
            Manifest.permission.BLUETOOTH_ADVERTISE -> "Bluetooth Advertising"
            Manifest.permission.BLUETOOTH -> "Bluetooth"
            Manifest.permission.BLUETOOTH_ADMIN -> "Bluetooth Administration"
            else -> permission.substringAfterLast(".")
        }
    }
    
    companion object {
        private const val TAG = "MainActivity"
    }
}