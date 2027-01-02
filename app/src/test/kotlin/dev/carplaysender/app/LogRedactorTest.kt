package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {
    /** Lines in the formats the app really logs. */
    private val log = """
        07-01 10:00:00.001 BT info Saved phone Bluetooth address: AA:BB:CC:DD:EE:01
        07-01 10:00:00.002 BT info Head unit services: 0000110b-0000-1000-8000-00805f9b34fb, 2d8d2466-e14d-451c-88bc-7301abea291a
        07-01 10:00:00.003 BT received Incoming connection on iAP2 from Anna's Mini
        07-01 10:00:00.004 IAP2 info Identified MINI03304 [sentByAcc=0x4E0C | rxFromDev=none]
        07-01 10:00:00.005 IAP2 info Wi-Fi config: ssid='DIRECT-xy Anna' ch=36 bssid=aa:bb:cc:dd:ee:01 sec=2 passLen=12
        07-01 10:00:00.006 WIFI info Joined DIRECT-xy Anna (local 192.168.5.20, gateway 192.168.5.1)
        07-01 10:00:00.007 MDNS received UDP: _airplay._tcp 'Anna's iPad' -> 192.168.5.7:7000 [deviceid=AA:BB:CC:DD:EE:02]
        07-01 10:00:00.008 MDNS received MCAST 192.168.5.7: R PTR=_raop._tcp.local->AABBCCDDEE02@Kitchen, left._raop._tcp.local | SRV=Den TV._airplay._tcp.local->Annas-iPad.local:7000 | ADDR=Annas-iPad.local=fe80::a8bb:ccff:fedd:ee02
        07-01 10:00:00.009 INFO info Pre-auth: name='MINI03304' model='NBTEVO' serialNumber='WMW123456' pi='6ba7b810-9dad-11d1-80b4-00c04fd430c8' sourceVersion='366.0'
        07-01 10:00:00.010 MDNS received MCAST x: R TXT=q[pk=00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff]
        07-01 10:00:00.011 EVENT received requestUI tel:+391234567
        07-01 10:00:00.012 SESSION info Failed: MINI03304 refused anna@example.com
    """.trimIndent()

    private val clean = LogRedactor.redact(log)

    @Test
    fun removesPersonalData() {
        listOf(
            "Anna", "MINI03304", "DIRECT-xy", "Kitchen", "left", "Den TV", "AA:BB", "aa:bb", "AABBCCDDEE02", "fe80",
            "WMW123456", "6ba7b810", "00112233", "+391234567", "example.com"
        ).forEach { assertFalse("$it is still in:\n$clean", it in clean) }
    }

    @Test
    fun keepsWhatDebuggingNeeds() {
        listOf(
            "07-01 10:00:00.001", "192.168.5.20", "gateway 192.168.5.1", "192.168.5.7:7000", "ch=36", "passLen=12",
            "0000110b-0000-1000-8000-00805f9b34fb", "2d8d2466-e14d-451c-88bc-7301abea291a",
            "_airplay._tcp", "model='NBTEVO'", "sourceVersion='366.0'", "sentByAcc=0x4E0C", "requestUI tel:"
        ).forEach { assertTrue("$it is missing from:\n$clean", it in clean) }
        assertEquals(log.lines().size, clean.lines().size)
    }

    @Test
    fun sameValueKeepsItsPlaceholder() {
        val lines = LogRedactor.redact("a AA:BB:CC:DD:EE:01\nb AA:BB:CC:DD:EE:02\nc aa-bb-cc-dd-ee-01").lines()
        assertEquals(listOf("a <MAC-1>", "b <MAC-2>", "c <MAC-1>"), lines)
    }

    @Test
    fun keepsItsOwnLabelsWhenADeviceHasTheSameName() {
        assertEquals(
            "07-01 10:00:00.001 BT info Connecting <NAME-1>\n07-01 10:00:00.002 IAP2-CMD sent <NAME-1>, <NAME-2>\n<NAME-1> info",
            LogRedactor.redact(
                "07-01 10:00:00.001 BT info Connecting BT\n07-01 10:00:00.002 IAP2-CMD sent BT, Anna\nBT info", knownNames = listOf("BT", "Anna")
            )
        )
    }

    @Test
    fun hidesWhichAppsWereUsed() {
        assertEquals(
            """
            07-01 10:00:00.001 SHIZUKU info CarDisplayService: Launched <APP-1> on 11 at Rect(0, 0 - 10, 10): 0
            07-01 10:00:00.002 SHIZUKU info CarDisplayService: removeTask(6673, <APP-2>) -> true
            07-01 10:00:00.003 APPS info Now on the phone: <APP-1>, <APP-3>
            """.trimIndent(),
            LogRedactor.redact(
                """
                07-01 10:00:00.001 SHIZUKU info CarDisplayService: Launched com.spotify.music on 11 at Rect(0, 0 - 10, 10): 0
                07-01 10:00:00.002 SHIZUKU info CarDisplayService: removeTask(6673, com.whatsapp) -> true
                07-01 10:00:00.003 APPS info Now on the phone: com.spotify.music, jp.co.yahoo.android.apps.navi
                """.trimIndent()
            )
        )
        assertEquals(
            "focus <APP-1>, then <APP-1> and <APP-1>; file /data/app/<APP-1>-xY1==/base.apk; kept dev.carplaysender.app/.MainActivity",
            LogRedactor.redact(
                "focus com.spotify.music/com.spotify.music.MainActivity, then com.spotify.music/.SpotifyMainActivity and com.spotify.music; " +
                    "file /data/app/com.spotify.music-xY1==/base.apk; kept dev.carplaysender.app/.MainActivity"
            )
        )
        assertEquals(
            "07-01 10:00:00.001 MUSIC info <NAME-1> is paused (last touch in the car 285 ms ago)\n07-01 10:00:00.002 MUSIC info <NAME-1> plays (no touch in the car yet)",
            LogRedactor.redact(
                "07-01 10:00:00.001 MUSIC info Spotify is paused (last touch in the car 285 ms ago)\n07-01 10:00:00.002 MUSIC info Spotify plays (no touch in the car yet)"
            )
        )
        val harmless = "Launched dev.carplaysender.app on 11, asked com.google.android.googlequicksearchbox; java.io.IOException at " +
            "androidx.compose.ui.Foo.bar, v0.3.0-beta.14, AirPlay 320.17.6, 192.168.1.101:7000, <NAME-1>._airplay._tcp.local, Host=carplay-sender.local."
        assertEquals(harmless, LogRedactor.redact(harmless))
    }

    @Test
    fun removesChassisNumbersButNotOtherLongValues() {
        assertEquals(
            "car <VIN-1>, again <VIN-1>, other (<VIN-2>) vin=<ID-1>",
            LogRedactor.redact("car WVWZZZ1JZ3W000001, again wvwzzz1jz3w000001, other (TESTBAVB13PT62218) vin=SHORT1")
        )
        val harmless = "frame 12345678901234567, carplaysender2026, build CP2A.260105.006, SM-S928B, sourceVersion='366.0'"
        assertEquals(harmless, LogRedactor.redact(harmless))
    }

    @Test
    fun removesKnownNamesButNotPartsOfWordsOrTheModel() {
        assertEquals(
            "Connecting <NAME-1>, Annabel, SM-S928B",
            LogRedactor.redact("Connecting Anna, Annabel, SM-S928B", knownNames = listOf("Anna", "SM-S928B"), keep = listOf("SM-S928B"))
        )
    }

    @Test
    fun removesDestinationsFromFailedLaunches() {
        assertEquals(
            "ERROR launch failed: Intent { act=android.intent.action.VIEW dat=google.navigation:<removed> pkg=<APP-1> }",
            LogRedactor.redact("ERROR launch failed: Intent { act=android.intent.action.VIEW dat=google.navigation:q=Via+Roma+1 pkg=com.google.android.apps.maps }")
        )
        assertEquals(
            "opened geo:<removed> and https://maps.example/dir?<removed>",
            LogRedactor.redact("opened geo:0,0?q=Via+Roma+1 and https://maps.example/dir?destination=Via+Roma")
        )
    }

    @Test
    fun removesWhatOtherDevicesNearbySayAboutThemselves() {
        val lines = LogRedactor.redact(
            """
            1 CTRL-MDNS <IPV6-1> R SRV=adb-X1._adb._tcp.local->Phone.local:5555 | TXT=adb-X1._adb-tls-connect._tcp.local[given_name=Anna 7a;serial=31ABCD12345;v=2.2],adb-X1._adb._tcp.local[serial=31ABCD12345]
            2 MCAST: _adb._tcp.local 'adb-X1' -> 192.168.5.9:5555 [given_name=Anna 7a,serial=31ABCD12345]
            3 MCAST 192.168.5.1: R TXT=CarPlay._airplay._tcp.local[features=0x4040280,0x61;fv=WifiCP0.1],Car._carplay-ctrl._tcp.local[srcvers=566.25.21]
            4 UDP: _airplay._tcp.local 'CarPlay' -> 192.168.5.1:7000 [features=0x4040280,0x61,fv=WifiCP0.1]
            """.trimIndent()
        )
        listOf("Anna", "31ABCD12345", "serial=").forEach { assertFalse("$it is still in:\n$lines", it in lines) }
        listOf("fv=WifiCP0.1]", "srcvers=566.25.21", "[features=0x4040280,0x61,fv=WifiCP0.1]", "_adb._tcp.local[<removed>]", "192.168.5.9:5555 [<removed>]")
            .forEach { assertTrue("$it is missing from:\n$lines", it in lines) }
    }

    @Test
    fun removesAnIpv6AddressBeforeAColon() {
        assertEquals(
            "from <IPV6-1>: R a=<IPV6-1>,<IPV6-2>: Q <IPV6-2>",
            LogRedactor.redact("from 2001:db8:6d9b:1:aaaa:bbff:fecc:ddee: R a=2001:db8:6d9b:1:aaaa:bbff:fecc:ddee,fe80::1: Q fe80::1")
        )
        assertEquals("01-02 11:54:16.029 at 11:54:16: done", LogRedactor.redact("01-02 11:54:16.029 at 11:54:16: done"))
    }

    @Test
    fun removesTheReceiversIdInEveryForm() {
        assertEquals(
            "[User-Agent=AirPlay/320.17.6, AirPlay-Receiver-Device-ID=<ID-1>] [AirPlay-Receiver-Device-ID=<ID-2>, Connection=close]",
            LogRedactor.redact("[User-Agent=AirPlay/320.17.6, AirPlay-Receiver-Device-ID=187723572702975] [AirPlay-Receiver-Device-ID=AABBCCDDEEFF, Connection=close]")
        )
    }

    @Test
    fun leavesOrdinaryTextAlone() {
        val text = "=== CRASH 2027-01-01 10:20:30.400 +0100 ===\n\tat dev.carplaysender.app.Foo\$bar$1.invoke(Foo.kt:12)\nSent SYN+ACK seq=43 ack=1 sess=1"
        assertEquals(text, LogRedactor.redact(text))
    }
}
