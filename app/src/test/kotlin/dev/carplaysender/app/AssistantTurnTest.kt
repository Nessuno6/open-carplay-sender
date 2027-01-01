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

    @Test
    fun `it ends without a reply, and in the end even if the microphone stays open`() {
        assertFalse(AssistantTurn(0).isOver(19_999) { false })
        assertTrue(AssistantTurn(0).isOver(20_000) { false })
        assertTrue(AssistantTurn(0).isOver(120_000) { true })
    }
}
