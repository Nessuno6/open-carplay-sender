package dev.carplaysender.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainAudioChannelTest {
    @Test
    fun aCallAndTheAssistantNeverSpeakAtOnce() = runBlocking {
        val channel = MainAudioChannel()
        val calling = CompletableDeferred<Unit>()
        val call = async { channel.speak { calling.await() } }
        yield()
        var spoke = false
        assertFalse(channel.speak { spoke = true })
        assertFalse(spoke)
        calling.complete(Unit)
        assertTrue(call.await())
        runCatching { channel.speak { error("broke off") } }
        assertTrue("free again", channel.speak { spoke = true })
        assertTrue(spoke)
    }

    @Test
    fun `speech waits until the music is closed, and music stays out while it lasts`() = runBlocking {
        val channel = MainAudioChannel()
        assertEquals("stream", channel.openMusic { "stream" })
        val speech = async { channel.take() }
        yield()
        assertTrue("the music loop sees that it has to close", channel.taken)
        assertFalse(speech.isCompleted)
        assertNull("no new music meanwhile", channel.openMusic { "another" })
        channel.musicClosed()
        assertTrue(speech.await())
        channel.release()
        assertEquals("again", channel.openMusic { "again" })
    }

    @Test
    fun `music that is just opening is waited for as well`() = runBlocking {
        val channel = MainAudioChannel()
        val answered = CompletableDeferred<Unit>()
        val music = async { channel.openMusic { answered.await(); "stream" } }
        yield()
        val speech = async { channel.take() }
        delay(50)
        assertFalse(speech.isCompleted)
        answered.complete(Unit)
        music.await()
        delay(50)
        assertFalse("open now, so it has to close first", speech.isCompleted)
        channel.musicClosed()
        assertTrue(speech.await())
    }

    @Test
    fun `without music speech starts at once, and a stuck stream does not block it forever`() = runBlocking {
        assertTrue(MainAudioChannel().take())
        val stuck = MainAudioChannel()
        stuck.openMusic { "stream" }
        assertFalse(stuck.take())
    }

    @Test
    fun `sound is slowed down and mixed without wrapping around`() {
        fun pcm(vararg samples: Int) = ByteArray(samples.size * 2) { i -> (samples[i / 2] shr (8 * (i % 2))).toByte() }
        assertArrayEquals(pcm(150, -150), Pcm.slowDown(pcm(100, 200, -100, -200), 2))
        assertArrayEquals(pcm(1, 2), Pcm.slowDown(pcm(1, 2), 1))
        assertArrayEquals(pcm(300, 32767, -32768, 7), Pcm.mix(pcm(100, 30000, -30000, 7), pcm(200, 30000, -30000)))
    }
}
