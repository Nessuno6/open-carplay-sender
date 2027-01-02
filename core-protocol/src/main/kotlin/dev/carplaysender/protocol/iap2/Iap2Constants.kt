package dev.carplaysender.protocol.iap2

object Iap2Constants {
    /** RFCOMM service exposed by the device (phone): this app registers and listens on it. */
    const val UUID_IAP2_DEVICE = "00000000-deca-fade-deca-deafdecacafe"
    /** CarPlay device capability UUID advertised in iPhone Bluetooth SDP / EIR (checked by BMW/Mini NBT Evo). */
    const val UUID_CARPLAY_DEVICE = "2d8d2466-e14d-451c-88bc-7301abea291a"
    /** Secondary iAP2 v2 service UUID advertised alongside Wireless iAP on iOS. */
    const val UUID_IAP2_V2_DEVICE = "02030302-1d19-415f-86f2-22a2106a0a77"
    /** RFCOMM service exposed by the accessory (head unit): this app dials it. */
    const val UUID_IAP2_ACCESSORY = "00000000-deca-fade-deca-deafdecacaff"

    /** 6-byte iAP2 link initialization / detection sequence. */
    val DETECT_SEQUENCE = byteArrayOf(
        0xFF.toByte(), 0x55, 0x02, 0x00, 0xEE.toByte(), 0x10
    )

    const val SOP_MSB: Byte = 0xFF.toByte()
    const val SOP_LSB: Byte = 0x5A
    const val HEADER_SIZE = 9

    // Link Control Byte Bitmasks
    const val CTRL_SYN = 0x80
    const val CTRL_ACK = 0x40
    const val CTRL_EAK = 0x20
    const val CTRL_RST = 0x10
    const val CTRL_SLP = 0x08

    // Control Session Message (CSM) Markers & Core Message IDs
    const val CSM_START_OF_MESSAGE = 0x4040
    const val MSG_REQUEST_AUTH_CERT = 0xAA00
    const val MSG_AUTH_CERT = 0xAA01
    const val MSG_REQUEST_AUTH_CHALLENGE = 0xAA02
    const val MSG_AUTH_RESPONSE = 0xAA03
    const val MSG_AUTH_FAILED = 0xAA04
    const val MSG_AUTH_SUCCEEDED = 0xAA05

    const val MSG_START_IDENTIFICATION = 0x1D00
    const val MSG_IDENTIFICATION_INFO = 0x1D01
    const val MSG_IDENTIFICATION_ACCEPTED = 0x1D02
    const val MSG_IDENTIFICATION_REJECTED = 0x1D03

    /** Accessory -> device. */
    const val MSG_BT_COMPONENT_INFO = 0x4E01
    /** Accessory -> device. */
    const val MSG_START_BT_CONNECTION_UPDATES = 0x4E03
    /** Device -> accessory. */
    const val MSG_BT_CONNECTION_UPDATE = 0x4E04
    /** Accessory -> device. */
    const val MSG_STOP_BT_CONNECTION_UPDATES = 0x4E05

    /**
     * Device -> accessory: asks the head unit for its Wi-Fi AP credentials.
     * Not to be confused with 0x5700/0x5701, where the accessory asks for the phone's Wi-Fi.
     */
    const val MSG_REQUEST_ACCESSORY_WIFI_CONFIG = 0x5702
    /** Accessory -> device: the head unit's AP credentials, see WIFI_CONFIG_PARAM_*. */
    const val MSG_ACCESSORY_WIFI_CONFIG = 0x5703

    /** Device -> accessory: param 0 (UTF-8 null-terminated) is the device name. */
    const val MSG_DEVICE_INFO_UPDATE = 0x4E09
    /** Device -> accessory: param 0 (UTF-8 null-terminated) is the device language (e.g. "en"). */
    const val MSG_DEVICE_LANGUAGE_UPDATE = 0x4E0A
    /** Device -> accessory: param 0 (UTF-8 null-terminated) is a session UUID identifying this phone across transports. */
    const val MSG_DEVICE_UUID_UPDATE = 0x4E0C
    /** Device -> accessory: param 0 (u8) is 1 when wireless CarPlay is available. */
    const val MSG_WIRELESS_CARPLAY_UPDATE = 0x4E0D
    /** Device -> accessory: param 0 (UTF-8 null-terminated) is the phone's Bluetooth address. */
    const val MSG_TRANSPORT_IDENTIFIER = 0x4E0E
    /** Device -> accessory: group 1 describes wireless availability. */
    const val MSG_CARPLAY_AVAILABILITY = 0x4300
    /** Accessory -> device: where to open the AirPlay session. */
    const val MSG_CARPLAY_START_SESSION = 0x4301

    /** Accessory -> device: subscribes to what is playing. Groups 0 and 1 list the wanted attributes. */
    const val MSG_START_NOW_PLAYING = 0x5000
    /** Device -> accessory. */
    const val MSG_NOW_PLAYING_UPDATE = 0x5001
    /** Accessory -> device. */
    const val MSG_STOP_NOW_PLAYING = 0x5002

    const val WIFI_CONFIG_PARAM_BSSID = 0
    const val WIFI_CONFIG_PARAM_SSID = 1
    const val WIFI_CONFIG_PARAM_PASSPHRASE = 2
    const val WIFI_CONFIG_PARAM_SECURITY_TYPE = 3
    const val WIFI_CONFIG_PARAM_CHANNEL = 4
}
