package dev.carplaysender.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTurnTest {
    @Test
    fun `a notification sound while it listens does not end the talk`() {
        val turn = AssistantTurn(0)
        turn.heard(800)
        assertFalse(turn.isOver(4_000) { error("not asked yet") })
        assertFalse("still listening", turn.isOver(4_300) { true })
        assertFalse("thinking", turn.isOver(12_000) { error("not asked yet") })
        turn.heard(12_100)
        assertFalse(turn.isOver(15_000) { false })
        assertTrue("replied and done", turn.isOver(15_600) { false })
    }

    /** As in a log of 2 January 2027: Gemini listened for 4 seconds and answered only in writing. */
    @Test
    fun `it ends when the music goes on, unless the assistant still listens or speaks`() {
        val turn = AssistantTurn(0)
        assertFalse(turn.isOver(3_000, musicIsBack = true) { true })
        assertFalse("not asked every moment", turn.isOver(3_020, musicIsBack = true) { error("not asked yet") })
        assertTrue(turn.isOver(8_000, musicIsBack = true) { false })
        val speaking = AssistantTurn(0).apply { heard(7_500) }
        assertFalse(speaking.isOver(8_000, musicIsBack = true) { error("not asked while it speaks") })
        assertTrue(speaking.isOver(8_500, musicIsBack = true) { false })
    }

    @Test
    fun `music counts as back only after a pause, and not for a single sound`() {
        fun MusicReturn.play(from: Long, to: Long, audible: Boolean) = apply { for (t in from..to step 20) heard(t, audible) }
        assertFalse("it never stopped", MusicReturn(0).play(20, 9_000, true).isBack(9_000))
        val music = MusicReturn(0).play(20, 400, true).play(420, 6_000, false)
        assertFalse(music.isBack(6_000))
        assertFalse("just a beep", music.play(6_020, 6_200, true).play(6_220, 7_000, false).isBack(7_000))
        music.play(7_020, 7_400, true).play(7_420, 7_600, false).play(7_620, 7_800, true) // a gap between two notes
        assertTrue(music.isBack(7_800))
        assertTrue("started by asking for it", MusicReturn(0).play(20, 5_000, false).play(5_020, 6_000, true).isBack(6_000))
    }

    @Test
    fun `it ends without a reply, and in the end even if the microphone stays open`() {
        assertFalse(AssistantTurn(0).isOver(19_999) { false })
        assertTrue(AssistantTurn(0).isOver(20_000) { false })
        assertTrue(AssistantTurn(0).isOver(120_000) { true })
    }
}
