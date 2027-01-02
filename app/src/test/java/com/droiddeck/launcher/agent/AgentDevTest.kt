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
}
