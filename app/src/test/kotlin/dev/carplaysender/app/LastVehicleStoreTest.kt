package dev.carplaysender.app

import android.content.Context
import dev.carplaysender.transport.LastConnectedVehicle
import dev.carplaysender.transport.SenderStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LastVehicleStoreTest {
    @Test
    fun persistsAndClearsBluetoothVehicle() {
        val context: Context = RuntimeEnvironment.getApplication()
        val store = SenderStore(context)
        assertNull(store.lastConnectedVehicle)

        val mini = LastConnectedVehicle(
            kind = LastConnectedVehicle.Kind.BLUETOOTH,
            name = "MINI 12345",
            addressOrHost = "AA:BB:CC:DD:EE:FF",
            connectedAtMs = 1_735_650_000_000L
        )
        store.lastConnectedVehicle = mini

        val reloaded = SenderStore(context).lastConnectedVehicle
        assertEquals(mini, reloaded)
        assertEquals(Target.Bluetooth("MINI 12345", "AA:BB:CC:DD:EE:FF"), reloaded?.toTarget())

        store.lastConnectedVehicle = null
        assertNull(SenderStore(context).lastConnectedVehicle)
    }

    @Test
    fun guideOpensOnceAndNotForWhoAlreadyUsedACar() {
        val context: Context = RuntimeEnvironment.getApplication()
        val store = SenderStore(context)
        assertFalse(store.guideSeen)
        store.lastConnectedVehicle = LastConnectedVehicle(LastConnectedVehicle.Kind.BLUETOOTH, "Car", "AA:BB:CC:DD:EE:FF")
        assertTrue(store.guideSeen)
        store.lastConnectedVehicle = null
        store.guideSeen = true
        assertTrue(SenderStore(context).guideSeen)
    }

    @Test
    fun persistsLanVehicleAndMapsTarget() {
        val context: Context = RuntimeEnvironment.getApplication()
        val store = SenderStore(context)
        val lan = LastConnectedVehicle(
            kind = LastConnectedVehicle.Kind.LAN,
            name = "DiPlay Tablet",
            addressOrHost = "192.168.1.42",
            port = 7000,
            connectedAtMs = 1_735_650_123_000L
        )
        store.lastConnectedVehicle = lan

        val reloaded = SenderStore(context).lastConnectedVehicle
        assertEquals(lan, reloaded)
        assertEquals(Target.Lan("DiPlay Tablet", "192.168.1.42", 7000), reloaded?.toTarget())
    }

    @Test
    fun tabOrderMatchesLastLeftCarsCenterSettingsRight() {
        assertEquals(
            listOf(SenderTab.Last, SenderTab.Cars, SenderTab.Settings),
            SenderTab.entries
        )
    }
}
