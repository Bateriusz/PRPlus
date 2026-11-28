package pl.prplus.archive.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.prplus.archive.ui.theme.Appearance
import pl.prplus.archive.ui.theme.legacyNavigationBackground

class AppearanceChoiceTest {
    @Test fun explicitPaletteDrivesLegacyScrimRegardlessOfSystemNightMode() {
        assertTrue(Appearance.DARK.useDarkPalette(false))
        assertFalse(Appearance.LIGHT.useDarkPalette(true))
        assertTrue(Appearance.SYSTEM.useDarkPalette(true))
        assertFalse(Appearance.SYSTEM.useDarkPalette(false))
        assertEquals(0xFF191919.toInt(), legacyNavigationBackground(Appearance.DARK.useDarkPalette(false)))
        assertEquals(0xFFF9F6F5.toInt(), legacyNavigationBackground(Appearance.LIGHT.useDarkPalette(true)))
    }
}
