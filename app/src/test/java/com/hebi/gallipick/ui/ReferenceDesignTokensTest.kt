package com.hebi.gallipick.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class ReferenceDesignTokensTest {
    @Test fun lightPaletteMatchesGreenAndGrayCatDesign() {
        assertEquals(Color(0xFF205F42), LightPalette.primary)
        assertEquals(Color.White, LightPalette.onPrimary)
        assertEquals(Color(0xFF1C1E21), LightPalette.ink)
        assertEquals(Color(0xFF5D6269), LightPalette.muted)
        assertEquals(Color(0xFFDDE1E5), LightPalette.line)
        assertEquals(Color(0xFFF7F8FA), LightPalette.background)
        assertEquals(Color.White, LightPalette.surface)
        assertEquals(Color(0xFFECEEF1), LightPalette.panel)
        assertEquals(Color(0xFFE1F1E7), LightPalette.selectedContainer)
        assertEquals(Color(0xFFE8EAED), LightPalette.iconContainer)
    }

    @Test fun darkPaletteMatchesGreenAndGrayCatDesign() {
        assertEquals(Color(0xFF43C681), DarkPalette.primary)
        assertEquals(Color(0xFF10261B), DarkPalette.onPrimary)
        assertEquals(Color(0xFFF5F6F7), DarkPalette.ink)
        assertEquals(Color(0xFFB1B6BD), DarkPalette.muted)
        assertEquals(Color(0xFF3B4046), DarkPalette.line)
        assertEquals(Color(0xFF111315), DarkPalette.background)
        assertEquals(Color(0xFF1C1F22), DarkPalette.surface)
        assertEquals(Color(0xFF292D31), DarkPalette.panel)
        assertEquals(Color(0xFF1F382C), DarkPalette.selectedContainer)
        assertEquals(Color(0xFF34383D), DarkPalette.iconContainer)
    }

    @Test fun commonDimensionsKeepReferenceSpacingAndAccessibleTargets() {
        assertEquals(48.dp, GalliUiMetrics.touchTarget)
        assertEquals(56.dp, GalliUiMetrics.headerHeight)
        assertEquals(8.dp, GalliUiMetrics.buttonCorner)
        assertEquals(12.dp, GalliUiMetrics.cardCorner)
        assertEquals(16.dp, GalliUiMetrics.dialogCorner)
        assertEquals(14.dp, GalliUiMetrics.navigationCorner)
        assertEquals(14.dp, GalliUiMetrics.cardPadding)
        assertEquals(10.dp, GalliUiMetrics.cardSpacing)
        assertEquals(24.dp, GalliUiMetrics.navigationIcon)
    }
}
