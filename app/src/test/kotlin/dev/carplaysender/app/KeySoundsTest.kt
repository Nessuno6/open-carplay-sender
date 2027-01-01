package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class KeySoundsTest {
    @Test
    fun `Android's own list of key sounds is read`() {
        val names = KeySounds.fileNames()
        assertEquals("KeypressStandard.ogg", names["FX_KEYPRESS_STANDARD"])
        assertEquals("KeypressDelete.ogg", names["FX_KEYPRESS_DELETE"])
    }
}
