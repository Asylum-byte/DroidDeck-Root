package com.droiddeck.launcher.session

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WindowsDesktopWallpaperTest {
    @Test fun theBitmapIsWrittenAsWineReadsIt() {
        val picture = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
        picture.eraseColor(Color.rgb(1, 2, 3))
        picture.setPixel(0, 0, Color.rgb(10, 20, 30))
        val bmp = WindowsDesktopWallpaper.bmp(picture)
        val head = ByteBuffer.wrap(bmp).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("BM", String(bmp, 0, 2, Charsets.US_ASCII))
        assertEquals(54 + 12 * 2, bmp.size)
        assertEquals(bmp.size, head.getInt(2))
        assertEquals(3 to 2, head.getInt(18) to head.getInt(22))
        assertEquals(24, head.getShort(28).toInt())
        assertEquals(listOf<Byte>(3, 2, 1), bmp.slice(54..56))
        assertEquals(listOf<Byte>(30, 20, 10), bmp.slice(66..68))
    }

    @Test fun everyKindOfArtFillsTheDesktop() {
        for ((width, height) in listOf(1920 to 620, 3840 to 1240, 600 to 900, 40 to 4000)) {
            val art = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            val picture = WindowsDesktopWallpaper.draw(art)
            assertEquals(600, picture.height)
            assertTrue("$width", picture.width in 1067..1920)
            for (x in listOf(0, picture.width - 1)) for ((y, brightest) in listOf(0 to 120, 599 to 220)) assertTrue(Color.red(picture.getPixel(x, y)) in 20..brightest)
        }
        for ((width, height) in listOf(1326 to 600, 800 to 696, 800 to 1422)) {
            val picture = WindowsDesktopWallpaper.filled(Bitmap.createBitmap(1067, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }, width, height)
            assertEquals(width to height, picture.width to picture.height)
            for (x in listOf(0, width - 1)) for (y in listOf(0, height - 1)) assertEquals(Color.WHITE, picture.getPixel(x, y))
        }
        val plain = WindowsDesktopWallpaper.draw(null)
        assertTrue(Color.blue(plain.getPixel(plain.width / 2, 300)) > Color.blue(plain.getPixel(0, 0)))
    }
}
