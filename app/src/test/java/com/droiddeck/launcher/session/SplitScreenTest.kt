package com.droiddeck.launcher.session

import org.junit.Assert.*
import org.junit.Test

class SplitScreenTest {
    @Test fun offeredOnlyWhereAndroidCanOpenItFromFullscreen() {
        assertFalse(SplitScreen.available(sdk = 31, supported = true, gameElsewhere = false))
        assertTrue(SplitScreen.available(sdk = 32, supported = true, gameElsewhere = false))
        assertFalse(SplitScreen.available(sdk = 35, supported = false, gameElsewhere = false))
    }

    @Test fun notOfferedWhileTheGameIsOnAnotherDisplay() {
        assertFalse(SplitScreen.available(sdk = 35, supported = true, gameElsewhere = true))
    }

    @Test fun aTouchBesideTheSessionKeepsTheFocusOnASingleDisplay() {
        assertTrue(SplitScreen.focusWentBeside(splitScreen = true, otherDisplay = false))
        assertFalse(SplitScreen.focusWentBeside(splitScreen = true, otherDisplay = true))
        assertFalse(SplitScreen.focusWentBeside(splitScreen = false, otherDisplay = false))
    }

    @Test fun pictureInPictureIsNotSplitScreen() {
        assertTrue(SplitScreen.active(multiWindow = true, pictureInPicture = false))
        assertFalse(SplitScreen.active(multiWindow = true, pictureInPicture = true))
        assertFalse(SplitScreen.active(multiWindow = false, pictureInPicture = false))
    }
}
