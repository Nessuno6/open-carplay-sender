package dev.carplaysender.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import dev.carplaysender.launcher.CarCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The phone call going on, for the car screen. Names and numbers stay in memory and are never logged. */
object CarPhone {
    private val _call = MutableStateFlow<CarCall?>(null)
    /** Null without a call, and always if Android does not let the app follow calls. */
    val call: StateFlow<CarCall?> = _call.asStateFlow()
    @Volatile private var listener: CallListener? = null

    fun answer() { listener?.answer() }
    /** Declines a call that rings, and ends any other. */
    fun end() { listener?.end() }
    fun toggleMute() { listener?.toggleMute() }

    /** Whether Android lets the app follow calls. Shizuku changes that, see `followCalls` of the service. */
    fun isAllowed(context: Context): Boolean =
        runCatching { context.getSystemService(TelecomManager::class.java)?.hasManageOngoingCallsPermission() == true }.getOrDefault(false)

    internal fun show(call: CarCall?, from: CallListener?) {
        listener = from
        _call.value = call
    }

    /** The state to show for one of Telecom's, null for a call that is over or not yet one. */
    internal fun stateOf(state: Int): CarCall.State? = when (state) {
        Call.STATE_RINGING, Call.STATE_SIMULATED_RINGING -> CarCall.State.INCOMING
        Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> CarCall.State.DIALING
        Call.STATE_ACTIVE -> CarCall.State.ACTIVE
        Call.STATE_HOLDING -> CarCall.State.ON_HOLD
        else -> null
    }

    /** Which of several calls matters most: one that wants an answer, then the one being talked on. */
    internal fun <T> mostUrgent(calls: List<T>, state: (T) -> CarCall.State?): T? =
        calls.filter { state(it) != null }.minByOrNull { state(it)!!.ordinal.let { order -> if (order == CarCall.State.ACTIVE.ordinal) 0.5 else order.toDouble() } }
}

/** Android binds this during calls, once the user has turned on phone calls in the car. */
class CallListener : InCallService() {
    private val open = ArrayList<Call>()
    private var muted = false
    private val changes = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = publish()
        override fun onDetailsChanged(call: Call, details: Call.Details) = publish()
    }

    override fun onCallAdded(call: Call) {
        open += call
        call.registerCallback(changes)
        publish()
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(changes)
        open -= call
        publish()
    }

    @Deprecated("Replaced by onMuteStateChanged in Android 14")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        muted = audioState?.isMuted ?: return
        publish()
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        muted = isMuted
        publish()
    }

    override fun onDestroy() {
        CarPhone.show(null, null)
        super.onDestroy()
    }

    private val current get() = CarPhone.mostUrgent(open) { CarPhone.stateOf(it.details.state) }

    private fun publish() {
        val call = current ?: return CarPhone.show(null, this)
        val details = call.details
        CarPhone.show(CarCall(nameOf(details), CarPhone.stateOf(details.state)!!, details.connectTimeMillis, muted), this)
    }

    private fun nameOf(details: Call.Details): String {
        val number = details.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
        return listOf(details.contactDisplayName, details.callerDisplayName).firstOrNull { !it.isNullOrBlank() }
            ?: number?.let(::contactOf) ?: number ?: "Unknown number"
    }

    private fun contactOf(number: String): String? {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }

    fun answer() { current?.takeIf { it.details.state == Call.STATE_RINGING }?.answer(VideoProfile.STATE_AUDIO_ONLY) }

    fun end() {
        val call = current ?: return
        if (call.details.state == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
    }

    fun toggleMute() = setMuted(!muted)
}
