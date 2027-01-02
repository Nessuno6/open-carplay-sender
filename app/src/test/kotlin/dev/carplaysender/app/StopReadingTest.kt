package dev.carplaysender.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class StopReadingTest {
    @Test
    fun endsAReaderThatIsStuckOnItsPipe() = runBlocking {
        val reading = CountDownLatch(1)
        val pipeClosed = CountDownLatch(1)
        val reader = launch(Dispatchers.IO) {
            reading.countDown()
            // Like a read from a silent pipe: only its other end can end this.
            while (true) try { pipeClosed.await(); break } catch (_: InterruptedException) { }
        }
        reading.await()
        withTimeout(5_000) { stopReading(listOf(reader)) { pipeClosed.countDown() } }
        assertTrue(reader.isCompleted)
    }
}
