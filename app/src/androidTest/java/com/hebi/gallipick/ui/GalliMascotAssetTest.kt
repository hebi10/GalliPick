package com.hebi.gallipick.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalliMascotAssetTest {
    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun allFiveScenesUseDistinctTransparentSquareArtwork() {
        val pairs = mascotPairs()
        assertEquals(5, pairs.size)
        assertEquals(5, pairs.map { it.second }.distinct().size)
        pairs.forEach { (oldId, monoId) ->
            val old = requireNotNull(BitmapFactory.decodeResource(resources, oldId))
            val mono = requireNotNull(BitmapFactory.decodeResource(resources, monoId))
            try {
                assertEquals(640, mono.width)
                assertEquals(640, mono.height)
                assertEquals(0, Color.alpha(mono.getPixel(0, 0)))
                assertEquals(0, Color.alpha(mono.getPixel(639, 639)))
                assertTrue("The neutral mascot must contain visible opaque pixels", countOpaque(mono) > 3000)
                assertNotEquals("Do not accidentally reference the old artwork", colorSampleHash(old), colorSampleHash(mono))
            } finally {
                old.recycle()
                mono.recycle()
            }
        }
    }

    @Test fun greenPropsDoNotObscureGreyFurInAnyOfTheSevenScenes() {
        val hashes = mutableSetOf<Long>()
        val assets = mascotPairs().map { it.second } +
            listOf(R.drawable.gp_cat_error_mono, R.drawable.gp_cat_backup_mono)
        assertEquals(GalliScene.entries.count { it != GalliScene.WELCOME }, assets.size)
        assets.forEach { monoId ->
            val mono = requireNotNull(BitmapFactory.decodeResource(resources, monoId))
            try {
                assertEquals(640, mono.width)
                assertEquals(640, mono.height)
                assertTrue(hashes.add(colorSampleHash(mono)))
                val opaque = countOpaque(mono)
                assertTrue(opaque > 3000)
                assertTrue(greenSamples(mono) < opaque / 4)
                var grey = 0
                for (y in 0 until mono.height step 4) for (x in 0 until mono.width step 4) {
                    val pixel = mono.getPixel(x, y)
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    if (Color.alpha(pixel) > 220 && r in 85..235 && maxOf(r, g, b) - minOf(r, g, b) < 20) grey++
                }
                assertTrue("The tabby must be visibly grey", grey > opaque / 3)
            } finally {
                mono.recycle()
            }
        }
    }

    @Test fun bamkongUsesThreeDistinctTransparentIllustrationsAndOnlyCompletionHasAGreenCheck() {
        val hashes = mutableSetOf<Long>()
        for (id in listOf(R.drawable.gp_bamkong_hdr, R.drawable.gp_bamkong_hero, R.drawable.gp_bamkong_finish)) {
            val art = requireNotNull(BitmapFactory.decodeResource(resources, id))
            try {
                assertEquals(1254, art.width)
                assertEquals(1254, art.height)
                assertTrue(hashes.add(colorSampleHash(art)))
                assertTrue(countOpaque(art) > 3000)
                assertEquals(0, Color.alpha(art.getPixel(0, 0)))
                assertEquals(0, Color.alpha(art.getPixel(1253, 1253)))
                if (id == R.drawable.gp_bamkong_finish) assertTrue(greenSamples(art) > 100)
                if (id == R.drawable.gp_bamkong_hdr) assertTrue(greenSamples(art) < 100)
            } finally {
                art.recycle()
            }
        }
    }

    @Test fun adaptiveLauncherLayersLeaveRoomForMasksAndRetainTransparentCorners() {
        listOf(R.drawable.gp_cat_avatar_mono, R.drawable.gp_launcher_avatar_monochrome).forEach { id ->
            val bitmap = requireNotNull(BitmapFactory.decodeResource(resources, id))
            try {
                assertEquals(432, bitmap.width)
                assertEquals(432, bitmap.height)
                assertTrue(countOpaque(bitmap) > 800)
                for (edge in listOf(0, 72, 360, 431)) {
                    assertEquals(0, Color.alpha(bitmap.getPixel(edge, 216)))
                    assertEquals(0, Color.alpha(bitmap.getPixel(216, edge)))
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun darkMascotsKeepTransparencyAndAddAThinContrastContour() {
        val darkAssets = listOf(
            R.drawable.gp_cat_organize_mono to R.drawable.gp_cat_organize_mono_dark,
            R.drawable.gp_cat_search_mono to R.drawable.gp_cat_search_mono_dark,
            R.drawable.gp_cat_protect_mono to R.drawable.gp_cat_protect_mono_dark,
            R.drawable.gp_cat_complete_mono to R.drawable.gp_cat_complete_mono_dark,
            R.drawable.gp_cat_empty_mono to R.drawable.gp_cat_empty_mono_dark,
            R.drawable.gp_cat_error_mono to R.drawable.gp_cat_error_mono_dark,
            R.drawable.gp_cat_backup_mono to R.drawable.gp_cat_backup_mono_dark,
        )
        darkAssets.forEach { (lightId, darkId) ->
            val light = requireNotNull(BitmapFactory.decodeResource(resources, lightId))
            val dark = requireNotNull(BitmapFactory.decodeResource(resources, darkId))
            try {
                assertEquals(640, dark.width)
                assertEquals(640, dark.height)
                assertEquals(0, Color.alpha(dark.getPixel(0, 0)))
                assertEquals(0, Color.alpha(dark.getPixel(639, 639)))
                assertTrue("Dark variant must remain transparent", countOpaque(dark) < 25000)
                assertTrue("Dark variant must contain an additional outline", opaqueAndEdgeSamples(dark) >= opaqueAndEdgeSamples(light))
                assertNotEquals("Dark variant must not reuse the light bitmap", colorSampleHash(light), colorSampleHash(dark))
            } finally {
                light.recycle()
                dark.recycle()
            }
        }
    }

    private fun opaqueAndEdgeSamples(bitmap: Bitmap): Int {
        var count = 0
        for (y in 0 until bitmap.height step 2) for (x in 0 until bitmap.width step 2) {
            if (Color.alpha(bitmap.getPixel(x, y)) > 24) count++
        }
        return count
    }

    private fun mascotPairs() = listOf(
        R.drawable.gp_cat_organize to R.drawable.gp_cat_organize_mono,
        R.drawable.gp_cat_search to R.drawable.gp_cat_search_mono,
        R.drawable.gp_cat_protect to R.drawable.gp_cat_protect_mono,
        R.drawable.gp_cat_complete to R.drawable.gp_cat_complete_mono,
        R.drawable.gp_cat_empty to R.drawable.gp_cat_empty_mono,
    )

    private fun countOpaque(bitmap: Bitmap): Int {
        var count = 0
        for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
            if (Color.alpha(bitmap.getPixel(x, y)) > 220) count++
        }
        return count
    }

    private fun greenSamples(bitmap: Bitmap): Int {
        var count = 0
        for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
            val c = bitmap.getPixel(x, y)
            if (Color.alpha(c) < 220) continue
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            if (g > 90 && g > r * 1.2f && g > b * 1.12f) count++
        }
        return count
    }

    private fun colorSampleHash(bitmap: Bitmap): Long {
        var hash = 17L
        for (y in 0 until bitmap.height step 11) for (x in 0 until bitmap.width step 11) {
            hash = (hash * 31L + bitmap.getPixel(x, y).toLong()) and 0x7FFF_FFFF_FFFF_FFFFL
        }
        return hash
    }
}
