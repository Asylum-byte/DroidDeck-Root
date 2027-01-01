package com.droiddeck.launcher.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentGuestSelectionTest {
    private val installedAppIds = setOf(646570L, 3180310L)

    @Test fun focusedInstalledGameIsSelected() {
        assertEquals(3180310L, AgentGuest.focusedInstalledSteamAppId(3180310L, installedAppIds))
    }

    @Test fun focusedInstalledGameIsActive() {
        assertEquals(
            3180310L,
            AgentGuest.activeInstalledSteamAppId(3180310L, listOf(769L, 3180310L), installedAppIds),
        )
    }

    @Test fun selectedSteamGameWinsOverStaleActiveSteamGame() {
        assertEquals(
            646570L,
            AgentGuest.preferredInstalledSteamAppId(646570L, 3180310L, installedAppIds),
        )
    }

    @Test fun validGamescopeGameFallsBackWhenSteamSelectionFails() {
        assertEquals(
            3180310L,
            AgentGuest.selectedOrActiveInstalledSteamAppId(
                Result.failure(IllegalStateException("agent unavailable")),
                3180310L,
                installedAppIds,
            ),
        )
    }

    @Test fun absentSelectionAndActiveGameRemainAValidNoSelection() {
        assertNull(AgentGuest.selectedOrActiveInstalledSteamAppId(Result.success(null), null, installedAppIds))
    }

    @Test(expected = IllegalStateException::class)
    fun selectionFailureWithoutGamescopeFallbackRemainsAnError() {
        AgentGuest.selectedOrActiveInstalledSteamAppId(
            Result.failure(IllegalStateException("agent unavailable")),
            null,
            installedAppIds,
        )
    }

    @Test fun soleFocusableInstalledGameRemainsActiveUnderSteamOverlay() {
        assertEquals(
            3180310L,
            AgentGuest.activeInstalledSteamAppId(769L, listOf(3180310L), installedAppIds),
        )
    }

    @Test fun ambiguousFocusableGamesAreIgnored() {
        assertNull(
            AgentGuest.activeInstalledSteamAppId(769L, listOf(646570L, 3180310L), installedAppIds),
        )
    }

    @Test fun soleBaselayerGameResolvesAmbiguousSteamOverlayFocus() {
        assertEquals(
            646570L,
            AgentGuest.activeInstalledSteamAppId(
                focusedAppId = 769L,
                focusableAppIds = listOf(646570L, 3180310L),
                installedAppIds = installedAppIds,
                baselayerAppIds = listOf(769L, 646570L),
            ),
        )
    }

    @Test fun steamClientFocusIsIgnored() {
        assertNull(AgentGuest.focusedInstalledSteamAppId(769L, installedAppIds))
    }

    @Test fun unknownGameFocusIsIgnored() {
        assertNull(AgentGuest.focusedInstalledSteamAppId(42L, installedAppIds))
    }

    @Test fun missingFocusSnapshotIsIgnored() {
        assertNull(AgentGuest.focusedInstalledSteamAppId(null, installedAppIds))
    }

    @Test fun nextFocusedAppPreservesCacheOnMissingFieldAndUpdatesExplicitValues() {
        assertEquals(413150L, AgentGuest.nextFocusedApp(413150L, hasFocused = false, focused = null))
        assertNull(AgentGuest.nextFocusedApp(413150L, hasFocused = true, focused = null))
        assertEquals(0L, AgentGuest.nextFocusedApp(413150L, hasFocused = true, focused = 0L))
        assertEquals(769L, AgentGuest.nextFocusedApp(413150L, hasFocused = true, focused = 769L))
        assertEquals(413150L, AgentGuest.nextFocusedApp(769L, hasFocused = true, focused = 413150L))
    }

    @Test fun nonSteamShortcutAliasResolvesFocusedAndOverlayGame() {
        val shortcutId = 2661780583L
        val aliases = mapOf(409720L to shortcutId)
        val installed = setOf(646570L, shortcutId)

        assertEquals(shortcutId, AgentGuest.focusedInstalledSteamAppId(409720L, installed, aliases))
        assertEquals(
            shortcutId,
            AgentGuest.activeInstalledSteamAppId(
                focusedAppId = 409720L,
                focusableAppIds = listOf(769L, 409720L),
                installedAppIds = installed,
                baselayerAppIds = listOf(413091L, 409720L, 769L),
                aliases = aliases,
            ),
        )
        assertEquals(
            shortcutId,
            AgentGuest.activeInstalledSteamAppId(
                focusedAppId = 769L,
                focusableAppIds = listOf(409720L),
                installedAppIds = installed,
                baselayerAppIds = listOf(413091L, 409720L, 769L),
                aliases = aliases,
            ),
        )
    }

    @Test fun nonSteamShortcutAliasResolvesFromTheBaselayerAlone() {
        val shortcutId = 2661780583L

        assertEquals(
            shortcutId,
            AgentGuest.activeInstalledSteamAppId(
                focusedAppId = 769L,
                focusableAppIds = listOf(769L),
                installedAppIds = setOf(646570L, shortcutId),
                baselayerAppIds = listOf(409720L),
                aliases = mapOf(409720L to shortcutId),
            ),
        )
    }

    @Test fun nonSteamShortcutAliasWinsOverInstalledSteamCopyWithSameAppId() {
        val shortcutId = 2661780583L
        val installed = setOf(409720L, shortcutId)
        val aliases = mapOf(409720L to shortcutId)

        assertEquals(shortcutId, AgentGuest.focusedInstalledSteamAppId(409720L, installed, aliases))
        assertEquals(409720L, AgentGuest.focusedInstalledSteamAppId(409720L, installed))
    }
}
