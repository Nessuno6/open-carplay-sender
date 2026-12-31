package dev.carplaysender.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.carplaysender.app.preview.AppDisplayActivity
import dev.carplaysender.app.update.UpdateUiState
import dev.carplaysender.dashboard.oneui.OneUiTheme
import dev.carplaysender.protocol.api.DiscoveredReceiver
import dev.carplaysender.transport.BluetoothBootstrapLink
import dev.carplaysender.transport.NsdReceiverDiscovery
import kotlinx.coroutines.launch

data class PairedDevice(val name: String, val address: String, val isHeadUnit: Boolean)

class MainActivity : ComponentActivity() {
    private val controller by lazy { (application as SenderApp).controller }
    private val updater by lazy { (application as SenderApp).updater }
    private var paired by mutableStateOf<List<PairedDevice>?>(null)
    private val receivers = mutableStateListOf<DiscoveredReceiver>()

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { loadPaired() }
    private val pairPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        loadPaired()
        if (granted.values.all { it }) launchPairNewCar()
    }
    private val discoverable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { loadPaired() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        updater.checkIfDue()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                loadPaired()
                receivers.clear()
                NsdReceiverDiscovery(this@MainActivity).discover(listOf("_airplay._tcp", "_carplay-ctrl._tcp")).collect { found ->
                    receivers.removeAll { it.name == found.name }
                    receivers += found
                }
            }
        }
        setContent {
            OneUiTheme {
                val stage by controller.stage.collectAsStateWithLifecycle()
                val target by controller.target.collectAsStateWithLifecycle()
                val showing by controller.showing.collectAsStateWithLifecycle()
                val log by controller.log.collectAsStateWithLifecycle()
                val listenOnlyBluetooth by controller.listenOnlyBluetooth.collectAsStateWithLifecycle()
                val lastVehicle by controller.lastVehicle.collectAsStateWithLifecycle()
                val updateState by updater.state.collectAsStateWithLifecycle()
                SenderScreen(
                    stage = stage,
                    target = target,
                    showing = showing,
                    lastVehicle = lastVehicle,
                    log = log,
                    paired = paired,
                    receivers = receivers,
                    listenOnlyBluetooth = listenOnlyBluetooth,
                    updateState = updateState,
                    onGrant = { permissions.launch(REQUIRED + OPTIONAL) },
                    onConnect = { SenderService.start(this, it) },
                    onPairNewCar = ::startPairNewCar,
                    onListenOnlyBluetooth = controller::setListenOnlyBluetooth,
                    onStop = { SenderService.stop(this) },
                    onForget = controller::forgetHeadUnits,
                    onAppDisplay = { startActivity(Intent(this, AppDisplayActivity::class.java)) },
                    onCheckUpdates = { updater.checkNow(userInitiated = true) },
                    onDownloadUpdate = {
                        if (updateState.downloadedApkPath != null) {
                            updater.installDownloadedIfReady(this)
                        } else {
                            updater.downloadAndInstall(this)
                        }
                    },
                    onCopyLog = {
                        val text = log.joinToString("\n", transform = ::formatLine)
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CarPlay log", text))
                    }
                )
            }
        }
    }

    private fun startPairNewCar() {
        val needed = REQUIRED + Manifest.permission.BLUETOOTH_ADVERTISE
        if (needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            pairPermissions.launch(needed)
            return
        }
        launchPairNewCar()
    }

    @SuppressLint("MissingPermission") // checked in startPairNewCar
    private fun launchPairNewCar() {
        SenderService.start(this, Target.PairNewCar)
        discoverable.launch(
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
        )
    }

    @SuppressLint("MissingPermission") // checked on the first line
    private fun loadPaired() {
        if (REQUIRED.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            paired = null
            return
        }
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        paired = adapter?.bondedDevices.orEmpty()
            .map { PairedDevice(it.name ?: it.address, it.address, BluetoothBootstrapLink.publishesAccessoryService(it)) }
            .sortedWith(compareByDescending<PairedDevice> { it.isHeadUnit }.thenBy { it.name.lowercase() })
    }

    private companion object {
        val REQUIRED = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        val OPTIONAL = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
    }
}
