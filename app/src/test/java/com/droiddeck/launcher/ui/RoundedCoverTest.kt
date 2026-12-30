package com.droiddeck.launcher.ui

import android.graphics.Bitmap
import coil.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RoundedCoverTest {
    @Test fun aFullPictureHidesTheTileBehindIt() = assertTrue(RoundedCover.hidesTile(rounded(alpha = false)))

    @Test fun aSeeThroughPictureKeepsTheTile() = assertFalse(RoundedCover.hidesTile(rounded(alpha = true)))

    private fun rounded(alpha: Boolean): Bitmap = runBlocking {
        val picture = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888).apply { setHasAlpha(alpha) }
        RoundedCover(8f).transform(picture, Size(60, 90))
    }
}
