package dev.carplaysender.protocol.api

sealed interface SessionStage {
    data object Idle : SessionStage
    data class BluetoothIap2(val detail: String) : SessionStage
    data class WifiHandoff(val ssid: String) : SessionStage
    data class Discovering(val manualHost: String? = null) : SessionStage
    data class Pairing(val method: AuthMethod, val step: String) : SessionStage
    data class RtspSetup(val command: String) : SessionStage
    data class Streaming(
        val receiverName: String,
        val display: DisplayConfig,
        val videoFps: Float = 0f,
        val videoBitrateKbps: Int = 0,
        val droppedFrames: Long = 0L
    ) : SessionStage
    data class Error(val reason: String, val recoverable: Boolean = true) : SessionStage
}

enum class AuthMethod {
    HAP_PAIR_VERIFY,
    MFI_SAP
}

data class ProtocolLogEntry(
    val timestampMs: Long,
    val layer: String,
    val direction: Direction,
    val summary: String,
    val payloadDump: String? = null
) {
    enum class Direction { TX, RX, INTERNAL }
}
