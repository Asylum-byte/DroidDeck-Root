package com.droiddeck.launcher.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.session.SessionPrefs
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LibraryHiddenLoadTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun list(account: String): File =
        File(SessionPrefs.activeSteamRoot(context), "userdata/$account/config/cloudstorage/cloud-storage-namespace-1.json")
            .also { it.parentFile!!.mkdirs() }

    @Test fun anAccountWithoutAHiddenListLoads() {
        list("701")
        assertTrue(LibraryHidden.load(context))
        assertEquals(emptySet<Long>(), LibraryHidden.steam)
    }

    @Test fun listsOfAnAccountThatCannotBeToldAreAFailure() {
        val lists = listOf(list("703"), list("704"))
        File(SessionPrefs.activeSteamRoot(context), "config/loginusers.vdf").delete()
        assertTrue(LibraryHidden.load(context))
        lists.last().writeText("[]")
        assertFalse(LibraryHidden.load(context))
    }

    @Test fun anUnreadableHiddenListIsAFailureUntilItWasReadOnce() {
        val file = list("702")
        file.writeText("[[")
        assertFalse(LibraryHidden.load(context))
        assertFalse(LibraryHidden.known)
        file.writeText("""[["user-collections.hidden",{"value":"{\"added\":[440],\"removed\":[]}"}]]""")
        assertTrue(LibraryHidden.load(context))
        assertEquals(setOf(440L), LibraryHidden.steam)
        file.writeText("[[")
        assertTrue(LibraryHidden.load(context))
        assertTrue(LibraryHidden.known)
        assertEquals(setOf(440L), LibraryHidden.steam)
    }
}
