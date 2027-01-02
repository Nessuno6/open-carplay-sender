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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.core.content.FileProvider
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.carplaysender.app.preview.AppDisplayActivity
import dev.carplaysender.app.update.UpdateUiState
import dev.carplaysender.dashboard.oneui.OneUiNavTransitions
import dev.carplaysender.dashboard.style.AppTheme
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.protocol.api.DiscoveredReceiver
import dev.carplaysender.shizuku.ShizukuAccess
import dev.carplaysender.shizuku.ShizukuState
import dev.carplaysender.transport.BluetoothBootstrapLink
import dev.carplaysender.transport.NsdReceiverDiscovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PairedDevice(val name: String, val address: String, val isHeadUnit: Boolean)

class PhoneActivity : ComponentActivity() {
    private val diagnostics by lazy { (application as SenderApp).diagnostics }
    private val controller by lazy { (application as SenderApp).controller }
    private val shizuku by lazy { (application as SenderApp).shizuku }
    private val updater by lazy { (application as SenderApp).updater }
    private var paired by mutableStateOf<List<PairedDevice>?>(null)
    private val receivers = mutableStateListOf<DiscoveredReceiver>()
    private var promptedShizukuThisLaunch = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { loadPaired() }
    private val pairPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        loadPaired()
        if (granted.values.all { it }) launchPairNewCar()
    }
    private val discoverable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { loadPaired() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                shizuku.recheck()
                // The guide explains Shizuku first and has a button for it.
                combine(shizuku.state, controller.guideSeen) { state, guideSeen -> state.takeIf { guideSeen } }.collect { state ->
                    if (state == ShizukuState.NeedsPermission && !promptedShizukuThisLaunch) {
                        promptedShizukuThisLaunch = true
                        shizuku.requestPermission()
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                loadPaired()
                receivers.clear()
                NsdReceiverDiscovery(this@PhoneActivity).discover(listOf("_airplay._tcp", "_carplay-ctrl._tcp")).collect { found ->
                    receivers.removeAll { it.name == found.name }
                    receivers += found
                }
            }
        }
        setContent {
            val settings by CarPreferences.get(this).settings.collectAsStateWithLifecycle()
            AppTheme(settings.style, dark = isSystemInDarkTheme()) {
                val stage by controller.stage.collectAsStateWithLifecycle()
                val target by controller.target.collectAsStateWithLifecycle()
                val showing by controller.showing.collectAsStateWithLifecycle()
                val listenOnlyBluetooth by controller.listenOnlyBluetooth.collectAsStateWithLifecycle()
                val phoneBluetoothAddress by controller.phoneBluetoothAddress.collectAsStateWithLifecycle()
                val lastVehicle by controller.lastVehicle.collectAsStateWithLifecycle()
                val updateState by updater.state.collectAsStateWithLifecycle()
                val shizukuState by shizuku.state.collectAsStateWithLifecycle()
                val lastCrashSummary by diagnostics.lastCrashSummary.collectAsStateWithLifecycle()
                val autoConnect by controller.autoConnect.collectAsStateWithLifecycle()
                val saveLogs by diagnostics.savingEnabled.collectAsStateWithLifecycle()
                val guideSeen by controller.guideSeen.collectAsStateWithLifecycle()
                val screens = rememberSaveableStateHolder() // keeps the tab and what was typed while the guide is open
                AnimatedContent(
                    guideSeen, label = "guide",
                    transitionSpec = {
                        if (targetState) OneUiNavTransitions.popEnter(this) togetherWith OneUiNavTransitions.popExit(this)
                        else OneUiNavTransitions.enter(this) togetherWith OneUiNavTransitions.exit(this)
                    }
                ) { seen ->
                    if (!seen) {
                        GuideScreen(
                            shizukuState = shizukuState,
                            nearbyAllowed = paired != null,
                            onRequestShizuku = { shizuku.requestPermission() },
                            onOpenShizukuApp = ::openShizukuApp,
                            onGrant = { permissions.launch(REQUIRED + OPTIONAL) },
                            onBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                            onClose = { controller.setGuideSeen(true) }
                        )
                    } else screens.SaveableStateProvider("main") {
                            SenderScreen(
                                stage = stage,
                                target = target,
                                showing = showing,
                                lastVehicle = lastVehicle,
                                log = controller.log,
                                lastCrashSummary = lastCrashSummary,
                                paired = paired,
                                receivers = receivers,
                                listenOnlyBluetooth = listenOnlyBluetooth,
                                phoneBluetoothAddress = phoneBluetoothAddress,
                                updateState = updateState,
                                shizukuState = shizukuState,
                                onRequestShizuku = { shizuku.requestPermission() },
                                onOpenShizukuApp = ::openShizukuApp,
                                onRecheckShizuku = { shizuku.recheck() },
                                onGrant = { permissions.launch(REQUIRED + OPTIONAL) },
                                onConnect = { SenderService.start(this@PhoneActivity, it) },
                                onPairNewCar = ::startPairNewCar,
                                onListenOnlyBluetooth = controller::setListenOnlyBluetooth,
                                onPhoneBluetoothAddress = { raw ->
                                    val ok = controller.setPhoneBluetoothAddress(raw)
                                    Toast.makeText(
                                        this@PhoneActivity,
                                        if (ok) {
                                            if (raw.isBlank()) "Bluetooth address cleared" else "Bluetooth address saved"
                                        } else {
                                            "Enter a valid MAC like AA:BB:CC:DD:EE:FF"
                                        },
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onStop = { SenderService.stop(this@PhoneActivity) },
                                onForget = controller::forgetHeadUnits,
                                onAppDisplay = { startActivity(Intent(this@PhoneActivity, AppDisplayActivity::class.java)) },
                                onCheckUpdates = { updater.checkNow(userInitiated = true) },
                                onDownloadUpdate = {
                                    if (updateState.downloadedApkPath != null) {
                                        updater.installDownloadedIfReady(this@PhoneActivity)
                                    } else {
                                        updater.downloadAndInstall(this@PhoneActivity)
                                    }
                                },
                                onCopyLog = ::copyDiagnosticLogs,
                                onShareLogs = { shareDiagnosticLogs() },
                                onClearLogs = {
                                    controller.clearLogs()
                                    Toast.makeText(this@PhoneActivity, "Saved logs cleared", Toast.LENGTH_SHORT).show()
                                },
                                autoConnect = autoConnect,
                                onAutoConnect = controller::setAutoConnect,
                                saveLogs = saveLogs,
                                onSaveLogs = diagnostics::setSavingEnabled,
                                onReportProblem = ::reportProblem,
                                onShowGuide = { controller.setGuideSeen(false) },
                                onTestCall = controller::testCall
                            )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        updater.checkOnOpen()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) AppIcons.apply(this)
    }

    private fun openShizukuApp() {
        val launch = packageManager.getLaunchIntentForPackage(ShizukuAccess.SHIZUKU_PACKAGE)
        if (launch != null) {
            startActivity(launch)
        } else {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ShizukuAccess.SHIZUKU_DOWNLOAD_URL)))
            }.onFailure {
                Toast.makeText(this, "Install Shizuku from shizuku.rikka.app", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun copyDiagnosticLogs() = withLogs("copy logs") {
        val names = namesToRemove()
        val details = reportDetails()
        val text = withContext(Dispatchers.IO) { diagnostics.buildFullReportText(controller.log.value.entries, details, names) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CarPlay diagnostic logs", text))
        Toast.makeText(this@PhoneActivity, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun shareDiagnosticLogs() = withLogs("share logs") {
        val file = exportLogs()
        val uri = FileProvider.getUriForFile(this@PhoneActivity, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "DriveBeam logs (${BuildConfig.VERSION_NAME})")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share diagnostic logs"))
    }

    /** Saves the log where a browser can pick it, then opens a prefilled GitHub issue. */
    private fun reportProblem() = withLogs("open the report") {
        val file = exportLogs()
        withContext(Dispatchers.IO) { ProblemReport.saveToDownloads(this@PhoneActivity, file) }
        Toast.makeText(this@PhoneActivity, "Attach ${file.name} from Downloads", Toast.LENGTH_LONG).show()
        startActivity(Intent(Intent.ACTION_VIEW, ProblemReport.issueUrl()))
    }

    private suspend fun exportLogs(): File {
        val names = namesToRemove()
        val details = reportDetails()
        return withContext(Dispatchers.IO) { diagnostics.exportShareFile(controller.log.value.entries, details, names) }
    }

    private fun withLogs(what: String, block: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@PhoneActivity, "Could not $what: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Names of the user's own devices, which could appear in log lines the redactor does not know. */
    private fun namesToRemove(): List<String> = buildList {
        paired?.forEach { add(it.name) }
        receivers.forEach { add(it.name) }
        controller.lastVehicle.value?.let { add(it.name) }
        controller.target.value?.takeIf { it != Target.PairNewCar }?.let { add(it.name) }
        Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)?.let { add(it) }
    }

    private fun reportDetails(): List<String> {
        val missing = (REQUIRED + OPTIONAL).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            .map { it.substringAfterLast('.') }
        return listOf(
            "Shizuku: ${shizuku.state.value::class.simpleName}",
            "Missing permissions: ${missing.joinToString().ifEmpty { "none" }}",
            "Wait for car to connect: ${if (controller.listenOnlyBluetooth.value) "on" else "off"}",
            "Stage: ${controller.stage.value::class.simpleName}"
        )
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
