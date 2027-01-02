package com.droiddeck.launcher.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentDevTest {
    @Test fun statusLinesBecomeTheCheckout() {
        val checkout = AgentDev.parseStatus("proot warning: something\ninstalled=abc1234def\nmain=0123456789\nbehind=12\nbranch=fix/zzz\nremotes=1\n")

        assertEquals(AgentDev.Checkout("abc1234def", "0123456789", 12, "fix/zzz", true), checkout)
    }

    @Test fun aMissingCountOrBranchIsLeftEmpty() {
        val checkout = AgentDev.parseStatus("fetched=0\ninstalled=abc\nmain=\nbranch=\nremotes=0\n")!!

        assertNull(checkout.behind)
        assertEquals("", checkout.main)
        assertEquals("", checkout.branch)
        assertFalse(checkout.remotes)
    }

    @Test fun outputWithoutTheInstalledCommitIsNotACheckout() {
        assertNull(AgentDev.parseStatus("No checkout at /root/DroidDeck"))
    }

    @Test fun terminalColoursAndCarriageReturnsAreDropped() {
        assertEquals("https://claude.ai/code/session_x", AgentDev.plain("\u001B[1;32mhttps://claude.ai/code/session_x\u001B[0m\r"))
    }

    @Test fun remoteControlsFirstQuestionsAreRecognised() {
        assertTrue(AgentDev.asksFirst("Error: Workspace not trusted"))
        assertTrue(AgentDev.asksFirst("Trust /root/DroidDeck? [y/N]"))
        assertTrue(AgentDev.asksFirst("Enable Remote Control? (y/n)"))
        assertFalse(AgentDev.asksFirst("Connected · waiting for sessions"))
    }

    @Test fun remoteControlsUnansweredQuestionIsRecognised() {
        assertTrue(AgentDev.asksFirst("Remote Control did not start: \"Enable Remote Control?\" got no answer"))
    }

    @Test fun aQuestionWithoutANewlineStaysPendingUntilTheLineEnds() {
        val pending = StringBuilder()

        assertEquals(listOf("Remote Control lets you continue this session"), AgentDev.feed(pending, "\u001B[1mRemote Control lets you continue this session\u001B[0m\r\n\nEnable Remote"))
        assertEquals(emptyList<String>(), AgentDev.feed(pending, " Control? (y/n) "))

        assertTrue(AgentDev.asksFirst(AgentDev.plain(pending.toString())))
    }

    @Test fun pendingOutputIsBounded() {
        val pending = StringBuilder()

        AgentDev.feed(pending, "x".repeat(10_000))

        assertEquals(4096, pending.length)
    }

    @Test fun onlyTheSameCommitIsCurrent() {
        assertTrue(AgentDev.Checkout("abc1234", "abc1234def", 0, "", true).current)
        assertFalse(AgentDev.Checkout("abc1234", "0123456789", 0, "", true).current)
        assertFalse(AgentDev.Checkout("", "0123456789", null, "", true).current)
    }

    @Test fun aFailedFetchIsCarriedIntoTheCheckout() {
        assertFalse(AgentDev.parseStatus("fetched=0\ninstalled=abc\nmain=abc1234\nbehind=0\nbranch=\nremotes=1\n")!!.fetched)
        assertTrue(AgentDev.parseStatus("installed=abc\nmain=abc1234\nbehind=0\nbranch=\nremotes=1\n")!!.fetched)
    }
}
