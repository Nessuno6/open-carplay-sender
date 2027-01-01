package dev.carplaysender.app

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Intent
import dev.carplaysender.transport.LastConnectedVehicle
import dev.carplaysender.transport.SenderStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothDevice

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AutoConnectTest.QuietApp::class)
class AutoConnectTest {
    /** Without the update check and Shizuku, which are not there in tests. */
    class QuietApp : SenderApp() {
        override fun onCreate() = Unit
    }

    private val app = RuntimeEnvironment.getApplication() as SenderApp
    private val store = SenderStore(app)

    @Before
    fun allowBluetooth() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        while (shadowOf(app).nextStartedService != null) Unit
    }

    private fun connected(address: String, action: String = BluetoothDevice.ACTION_ACL_CONNECTED): Intent? {
        AutoConnectReceiver().onReceive(app, Intent(action).putExtra(BluetoothDevice.EXTRA_DEVICE, ShadowBluetoothDevice.newInstance(address)))
        return shadowOf(app).nextStartedService
    }

    @Test
    fun startsOnlyForKnownCars() {
        store.addKnownCar(CAR)
        assertNull(connected("11:22:33:44:55:66"))
        assertNull(connected(CAR, BluetoothDevice.ACTION_ACL_DISCONNECTED))
        val started = connected(CAR)
        assertNotNull(started)
        assertEquals(CAR, started!!.getStringExtra("address"))
        assertTrue(started.getBooleanExtra("automatic", false))
    }

    @Test
    fun staysQuietWhenTurnedOffWithoutPermissionOrDuringASession() {
        store.addKnownCar(CAR)
        app.controller.setAutoConnect(false)
        assertNull(connected(CAR))
        app.controller.setAutoConnect(true)

        app.controller.target.value = Target.Bluetooth("other", "11:22:33:44:55:66")
        assertNull(connected(CAR))
        app.controller.target.value = null

        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertNull(connected(CAR))
    }

    @Test
    fun knowsTheLastCarFromOlderVersionsUntilCarsAreForgotten() {
        assertEquals(emptySet<String>(), store.knownCars)
        store.lastConnectedVehicle = LastConnectedVehicle(LastConnectedVehicle.Kind.LAN, "Tablet", "192.168.1.2")
        assertEquals(emptySet<String>(), store.knownCars)
        store.lastConnectedVehicle = LastConnectedVehicle(LastConnectedVehicle.Kind.BLUETOOTH, "Mini", CAR)
        assertEquals(setOf(CAR), store.knownCars)
        store.addKnownCar("11:22:33:44:55:66")
        assertEquals(setOf(CAR, "11:22:33:44:55:66"), store.knownCars)
        store.forgetHeadUnits()
        assertEquals(emptySet<String>(), store.knownCars)
    }

    private companion object {
        const val CAR = "AA:BB:CC:DD:EE:FF"
    }
}
