package dev.carplaysender.protocol

import dev.carplaysender.protocol.bplist.PlistValue.PArray
import dev.carplaysender.protocol.bplist.PlistValue.PDict
import dev.carplaysender.protocol.bplist.PlistValue.PInt
import dev.carplaysender.protocol.bplist.PlistValue.PString
import dev.carplaysender.protocol.crypto.SessionKeys
import dev.carplaysender.protocol.session.AudioCodec
import dev.carplaysender.protocol.session.AudioFormatSpec
import dev.carplaysender.protocol.session.AudioPacketCodec
import dev.carplaysender.protocol.session.CarPlayAudio
import dev.carplaysender.protocol.session.ReceiverInfo
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioProtocolTest {
    private val key = ByteArray(32) { (it * 7 + 3).toByte() }

    @Test
    fun `audio packet seal and open round-trips header, payload and counter`() {
        val payload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
        val wire = AudioPacketCodec.seal(
            key32 = key,
            payloadType = 102,
            sequence = 0x1234,
            timestamp = 0x00010400,
            ssrc = 0x55AA1122,
            counter = 42L,
            payload = payload
        )
        assertEquals(payload.size + AudioPacketCodec.OVERHEAD_BYTES, wire.size)
        assertEquals(0x80.toByte(), wire[0])
        assertEquals(102.toByte(), wire[1])

        val opened = AudioPacketCodec.open(key, wire)
        assertEquals(102, opened.payloadType)
        assertEquals(0x1234, opened.sequence)
        assertEquals(0x00010400, opened.timestamp)
        assertEquals(0x55AA1122, opened.ssrc)
        assertEquals(42L, opened.counter)
        assertArrayEquals(payload, opened.payload)
    }

    @Test
    fun `AAD authenticates bytes 4 to 11 only, not bytes 0 to 3`() {
        val wire = AudioPacketCodec.seal(key, 100, 1, 960, 0x12345678, 7L, byteArrayOf(1, 2, 3, 4))

        // Mutating bytes 0..3 (RTP version/PT/seq) is NOT part of AAD in CarPlay audio.
        val mutatedHead = wire.copyOf().apply { this[1] = 0x60 }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), AudioPacketCodec.open(key, mutatedHead).payload)

        // Mutating timestamp (bytes 4..7), SSRC (bytes 8..11), ciphertext or counter must fail.
        for (index in listOf(4, 7, 8, 11, 12, wire.size - 1)) {
            val tampered = wire.copyOf().apply { this[index] = (this[index].toInt() xor 0x01).toByte() }
            assertThrows<IllegalArgumentException>("tampering byte $index should fail") {
                AudioPacketCodec.open(key, tampered)
            }
        }
        assertThrows<IllegalArgumentException> { AudioPacketCodec.open(key, ByteArray(35)) }
    }

    @Test
    fun `swapEndian16 swaps PCM sample byte order and rejects odd lengths`() {
        val le = byteArrayOf(0x34, 0x12, 0x78, 0x56)
        val be = AudioPacketCodec.swapEndian16(le)
        assertArrayEquals(byteArrayOf(0x12, 0x34, 0x56, 0x78), be)
        assertArrayEquals(le, AudioPacketCodec.swapEndian16(be))
        assertThrows<IllegalArgumentException> { AudioPacketCodec.swapEndian16(byteArrayOf(1, 2, 3)) }
    }

    @Test
    fun `packets with contributing sources and a header extension are opened`() {
        val key = ByteArray(32) { it.toByte() }
        val wire = AudioPacketCodec.seal(key, 100, 1, 480, 7, 3L, byteArrayOf(5, 6, 7, 8))
        val extra = byteArrayOf(0, 0, 0, 1) + byteArrayOf(0x10, 0, 0, 1, 9, 9, 9, 9)
        val longer = wire.copyOfRange(0, 12) + extra + wire.copyOfRange(12, wire.size)
        longer[0] = 0x91.toByte() // one source, and an extension
        assertEquals(listOf<Byte>(5, 6, 7, 8), AudioPacketCodec.open(key, longer).payload.toList())
        longer[0] = 0x9F.toByte() // claims more than there is
        assertTrue(runCatching { AudioPacketCodec.open(key, longer) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `timing sync packet matches AirPlay 20-byte RTCP layout`() {
        val first = AudioPacketCodec.buildTimingSync(true, 1, 960, 0x0102030405060708L, 1920)
        assertEquals(20, first.size)
        val buf = ByteBuffer.wrap(first).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0x90.toByte(), buf.get())
        assertEquals(0xD4.toByte(), buf.get())
        assertEquals(1.toShort(), buf.short)
        assertEquals(960, buf.int)
        assertEquals(0x0102030405060708L, buf.long)
        assertEquals(1920, buf.int)

        val later = AudioPacketCodec.buildTimingSync(false, 2, 48000, 0L, 48000)
        assertEquals(0x80.toByte(), later[0])
    }

    @Test
    fun `mediaOutput and mediaInput derive distinct keys for the same streamConnectionID`() {
        val secret = ByteArray(32) { it.toByte() }
        val outKey = SessionKeys.mediaOutput(secret, 987654321L)
        val inKey = SessionKeys.mediaInput(secret, 987654321L)
        assertEquals(32, outKey.size)
        assertEquals(32, inKey.size)
        assertFalse(outKey.contentEquals(inKey))
        assertNotEquals(
            SessionKeys.mediaOutput(secret, 1L).contentToString(),
            SessionKeys.mediaOutput(secret, 2L).contentToString()
        )
    }

    @Test
    fun `ReceiverInfo selects DiPlay default media, prompt and voice formats`() {
        val info = ReceiverInfo.parse(
            diplayInfo(
                listOf(
                    fmt(100, "compatibility", 0xC3FC, 0x4154),
                    fmt(101, "compatibility", 0xC3FC, 0),
                    fmt(100, "default", 0x7000C3FC, 0x70004154),
                    fmt(100, "alert", 0x7000C3FC, 0),
                    fmt(100, "media", 0xC3FC, 0),
                    fmt(100, "telephony", 0x70004154, 0x70004154),
                    fmt(100, "speechRecognition", 0x70004154, 0x70004154),
                    fmt(101, "default", 0x7000C3FC, 0),
                    fmt(102, "media", 0x800000, 0)
                )
            )
        )
        assertTrue(info.supportsAudio)

        val media = info.selectMediaStream()!!
        assertEquals(CarPlayAudio.STREAM_MEDIA, media.type)
        assertEquals(AudioFormatSpec.AAC_LC_48K_STEREO, media.format)
        assertEquals(1, java.lang.Long.bitCount(media.format.bit))

        val prompt = info.selectPromptStream()!!
        assertEquals(CarPlayAudio.STREAM_ALT, prompt.type)
        assertEquals(AudioFormatSpec.OPUS_48K_MONO, prompt.format)
        assertFalse(prompt.supportsMic)

        val speech = info.selectVoiceStream(CarPlayAudio.TYPE_SPEECH)!!
        assertEquals(CarPlayAudio.STREAM_MAIN, speech.type)
        assertEquals(CarPlayAudio.TYPE_SPEECH, speech.audioType)
        assertEquals(AudioFormatSpec.OPUS_24K_MONO, speech.format, "as an iPhone does for Siri")
        assertEquals(AudioFormatSpec.OPUS_48K_MONO, info.selectVoiceStream(CarPlayAudio.TYPE_TELEPHONY)!!.format)
        assertTrue(speech.supportsMic)
    }

    @Test
    fun `ReceiverInfo falls back to PCM when Opus mic is absent and handles no-audio receivers`() {
        val noOpusMic = ReceiverInfo.parse(
            diplayInfo(listOf(fmt(100, "speechRecognition", 0x70004154, 0x4154)))
        )
        val speech = noOpusMic.selectVoiceStream(CarPlayAudio.TYPE_SPEECH)!!
        assertEquals(AudioCodec.PCM, speech.format.codec)
        assertEquals(AudioFormatSpec.PCM_48K_MONO, speech.format)
        assertTrue(speech.supportsMic)

        val noMic = ReceiverInfo.parse(
            diplayInfo(listOf(fmt(100, "speechRecognition", 0x70004154, 0)))
        )
        val outOnly = noMic.selectVoiceStream(CarPlayAudio.TYPE_SPEECH)!!
        assertEquals(AudioFormatSpec.OPUS_24K_MONO, outOnly.format)
        assertFalse(outOnly.supportsMic)

        val noAudio = ReceiverInfo.parse(diplayInfo(emptyList()))
        assertFalse(noAudio.supportsAudio)
        assertNull(noAudio.selectMediaStream())
        assertNull(noAudio.selectPromptStream())
        assertNull(noAudio.selectVoiceStream(CarPlayAudio.TYPE_SPEECH))
    }

    @Test
    fun `every way to open speech is known, for cars that refuse the first`() {
        val info = ReceiverInfo.parse(diplayInfo(listOf(fmt(100, "compatibility", 0x50, 0x50), fmt(100, "speechRecognition", 0x70000040, 0x30000040))))
        val speech = info.voiceStreams(CarPlayAudio.TYPE_SPEECH)
        assertEquals(listOf(AudioFormatSpec.OPUS_24K_MONO, AudioFormatSpec.OPUS_16K_MONO, AudioFormatSpec.PCM_24K_MONO), speech.map { it.format })
        assertTrue(speech.all { it.supportsMic && it.audioType == CarPlayAudio.TYPE_SPEECH })
        val calls = info.voiceStreams(CarPlayAudio.TYPE_TELEPHONY)
        assertEquals(listOf(AudioFormatSpec.PCM_24K_MONO, AudioFormatSpec.PCM_16K_MONO), calls.map { it.format })
        assertEquals("100/compatibility out=0x50 in=0x50, 100/speechRecognition out=0x70000040 in=0x30000040", info.describeAudio())
    }

    private fun fmt(type: Long, audioType: String, out: Long, input: Long): PDict {
        val map = linkedMapOf(
            "type" to PInt(type),
            "audioType" to PString(audioType),
            "audioOutputFormats" to PInt(out)
        )
        if (input != 0L) map["audioInputFormats"] = PInt(input)
        return PDict(map)
    }

    private fun diplayInfo(formats: List<PDict>): PDict {
        val map = linkedMapOf(
            "name" to PString("DiPlay"),
            "displays" to PArray(
                listOf(
                    PDict(
                        mapOf(
                            "type" to PInt(110),
                            "uuid" to PString("main"),
                            "widthPixels" to PInt(1280),
                            "heightPixels" to PInt(720)
                        )
                    )
                )
            )
        )
        if (formats.isNotEmpty()) map["audioFormats"] = PArray(formats)
        return PDict(map)
    }
}
