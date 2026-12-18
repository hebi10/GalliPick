package com.hebi.gallipick.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class AppThemeContrastTest {
    @Test fun textAndActionColorsRemainReadableInBothThemes() {
        for (palette in listOf(LightPalette, DarkPalette)) {
            for (surface in listOf(palette.background, palette.surface, palette.panel)) {
                assertContrast(palette.ink, surface)
                assertContrast(palette.muted, surface)
            }
            assertContrast(palette.ink, palette.selectedContainer)
            assertContrast(palette.muted, palette.selectedContainer)
            assertContrast(palette.ink, palette.iconContainer)
            assertContrast(palette.muted, palette.iconContainer)
        }
    }

    @Test fun primaryButtonsAndSelectionLabelsRemainReadableInBothThemes() {
        for (palette in listOf(LightPalette, DarkPalette)) {
            assertContrast(palette.onPrimary, palette.primary)
            assertContrast(palette.primary, palette.selectedContainer)
            assertContrast(palette.primary, palette.background)
            assertContrast(palette.primary, palette.surface)
            assertContrast(palette.primary, palette.panel)
        }
    }

    @Test fun semanticActionsAndNoticesRemainReadableInBothThemes() {
        for (palette in listOf(LightPalette, DarkPalette)) {
            for (tone in listOf(palette.safe, palette.destructive, palette.caution)) {
                assertContrast(tone.accent, palette.background)
                assertContrast(tone.accent, palette.surface)
                assertContrast(tone.accent, palette.panel)
                assertContrast(tone.onAccent, tone.accent)
                assertContrast(tone.onContainer, tone.container)
            }
        }
    }

    private fun assertContrast(foreground: Color, background: Color) {
        val lighter = maxOf(foreground.luminance(), background.luminance())
        val darker = minOf(foreground.luminance(), background.luminance())
        assertTrue("Text contrast is below 4.5:1", (lighter + .05f) / (darker + .05f) >= 4.5f)
    }
}
