package dev.carplaysender.transport

import android.content.Context
import android.util.Base64
import dev.carplaysender.protocol.crypto.AccessoryIdentity
import dev.carplaysender.protocol.crypto.ControllerIdentity
import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.crypto.KeyPairBytes
import dev.carplaysender.protocol.session.PairingStore
import java.security.SecureRandom
import java.util.UUID

/** Last vehicle that successfully established a CarPlay session. */
data class LastConnectedVehicle(
    val kind: Kind,
    val name: String,
    val addressOrHost: String,
    val port: Int = 7000,
    val connectedAtMs: Long = 0L,
) {
    enum class Kind { BLUETOOTH, LAN }
}

/** This phone's CarPlay identity and the head units it has paired with, in app-private storage. */
class SenderStore(context: Context) : PairingStore {
    private val prefs = context.getSharedPreferences("sender_identity", Context.MODE_PRIVATE)

    val identity: ControllerIdentity by lazy {
        val id = prefs.getString("id", null)
        val private = bytes("private")
        val public = bytes("public")
        if (id != null && private != null && public != null) {
            ControllerIdentity(id, KeyPairBytes(private, public))
        } else {
            ControllerIdentity(UUID.randomUUID().toString().uppercase(), CryptoPrimitives.generateEd25519KeyPair()).also {
                prefs.edit().putString("id", it.id)
                    .putString("private", encode(it.ed25519.privateKey))
                    .putString("public", encode(it.ed25519.publicKey)).apply()
            }
        }
    }

    /** A stable, locally administered address: Android hides the real one from apps. */
    val deviceId: String by lazy {
        prefs.getString("device_id", null) ?: ByteArray(6).also(SecureRandom()::nextBytes)
            .also { it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() }
            .joinToString(":") { "%02X".format(it) }
            .also { prefs.edit().putString("device_id", it).apply() }
    }

    override fun find(deviceId: String): AccessoryIdentity? {
        val key = bytes("unit.$deviceId.key") ?: return null
        return AccessoryIdentity(prefs.getString("unit.$deviceId.id", "").orEmpty(), key)
    }

    override fun save(deviceId: String, accessory: AccessoryIdentity) {
        prefs.edit().putString("unit.$deviceId.id", accessory.id)
            .putString("unit.$deviceId.key", encode(accessory.ed25519PublicKey)).apply()
    }

    fun forgetHeadUnits() {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("unit.") }.forEach(::remove) }
            .putStringSet("known_cars", emptySet()).apply()
    }

    /** Start CarPlay by itself when one of [knownCars] connects over Bluetooth. */
    var autoConnect: Boolean
        get() = prefs.getBoolean("auto_connect", true)
        set(value) { prefs.edit().putBoolean("auto_connect", value).apply() }

    /** Whether the guide for the first connection was closed. Who already used a car does not need it. */
    var guideSeen: Boolean
        get() = prefs.getBoolean("guide_seen", lastConnectedVehicle != null)
        set(value) { prefs.edit().putBoolean("guide_seen", value).apply() }

    /** Bluetooth addresses of cars that have run a CarPlay session. */
    val knownCars: Set<String>
        get() = prefs.getStringSet("known_cars", null)?.toSet()
            // Before this list existed, only the last car was remembered.
            ?: setOfNotNull(lastConnectedVehicle?.takeIf { it.kind == LastConnectedVehicle.Kind.BLUETOOTH }?.addressOrHost)

    fun addKnownCar(address: String) {
        prefs.edit().putStringSet("known_cars", knownCars + address).apply()
    }

    /** When true, wait for the car to open the Bluetooth link instead of dialling out. */
    var listenOnlyBluetooth: Boolean
        get() = prefs.getBoolean("listen_only_bt", false)
        set(value) { prefs.edit().putBoolean("listen_only_bt", value).apply() }

    /**
     * This phone's real hardware Bluetooth MAC address (XX:XX:XX:XX:XX:XX), used as the `id` TXT
     * record when advertising `_carplay-ctrl._tcp` so head units (e.g. BMW/Mini NBT Evo) match the
     * Wi-Fi peer to the Bluetooth iAP2 device. Populated automatically via Shizuku or manually in Settings.
     */
    var phoneBluetoothAddress: String?
        get() = normalizeBluetoothMac(prefs.getString("phone_bt_address", null))
        set(value) {
            val clean = normalizeBluetoothMac(value)
            prefs.edit().apply {
                if (clean == null) remove("phone_bt_address") else putString("phone_bt_address", clean)
            }.apply()
        }

    companion object {
        private val MAC_REGEX = Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")

        fun normalizeBluetoothMac(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim().replace('-', ':').uppercase()
            if (!MAC_REGEX.matches(cleaned)) return null
            if (cleaned == "02:00:00:00:00:00" || cleaned == "00:00:00:00:00:00") return null
            return cleaned
        }
    }

    /** Most recently connected head unit (Bluetooth MAC or LAN host:port). */
    var lastConnectedVehicle: LastConnectedVehicle?
        get() {
            val kindName = prefs.getString("last_vehicle_kind", null) ?: return null
            val kind = runCatching { LastConnectedVehicle.Kind.valueOf(kindName) }.getOrNull() ?: return null
            val name = prefs.getString("last_vehicle_name", null)?.takeIf { it.isNotBlank() } ?: return null
            val addr = prefs.getString("last_vehicle_addr", null)?.takeIf { it.isNotBlank() } ?: return null
            val port = prefs.getInt("last_vehicle_port", 7000)
            val ts = prefs.getLong("last_vehicle_ts", 0L)
            return LastConnectedVehicle(kind, name, addr, port, ts)
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) {
                editor.remove("last_vehicle_kind")
                    .remove("last_vehicle_name")
                    .remove("last_vehicle_addr")
                    .remove("last_vehicle_port")
                    .remove("last_vehicle_ts")
            } else {
                editor.putString("last_vehicle_kind", value.kind.name)
                    .putString("last_vehicle_name", value.name)
                    .putString("last_vehicle_addr", value.addressOrHost)
                    .putInt("last_vehicle_port", value.port)
                    .putLong("last_vehicle_ts", value.connectedAtMs)
            }
            editor.apply()
        }

    private fun bytes(key: String) = prefs.getString(key, null)?.let { Base64.decode(it, Base64.NO_WRAP) }
    private fun encode(value: ByteArray) = Base64.encodeToString(value, Base64.NO_WRAP)
}
