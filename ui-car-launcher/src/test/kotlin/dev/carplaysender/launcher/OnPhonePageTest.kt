package dev.carplaysender.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class OnPhonePageTest {
    @Test
    fun `the notice names up to two apps`() {
        assertEquals("Open on your phone", onPhoneTitle(emptyList()))
        assertEquals("Maps is open on your phone", onPhoneTitle(listOf("Maps")))
        assertEquals("Maps and Spotify are open on your phone", onPhoneTitle(listOf("Maps", "Spotify")))
        assertEquals("3 apps are open on your phone", onPhoneTitle(listOf("Maps", "Spotify", "Chat")))
    }
}
