package com.hebi.gallipick.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCompressionPolicyTest {
    @Test fun animatedOrUnsupportedSourcesCannotBecomeStaticCopies() {
        assertTrue(supportsPhotoCopy("image/webp", animated = false))
        assertTrue(!supportsPhotoCopy("image/webp", animated = true))
        assertTrue(!supportsPhotoCopy("image/gif", animated = true))
        assertTrue(!supportsPhotoCopy("image/x-adobe-dng", animated = false))
    }

    @Test fun longEdgeAndQualityDependOnModeWithoutStretchingOrUpscaling() {
        assertEquals(PhotoJpegPlan(1600, 1200, 75), photoJpegPlan(4000, 3000, compact = true))
        assertEquals(PhotoJpegPlan(1920, 2560, 88), photoJpegPlan(3000, 4000, compact = false))
        assertEquals(PhotoJpegPlan(120, 90, 88), photoJpegPlan(120, 90, compact = false))
        assertEquals(PhotoJpegPlan(1600, 1, 75), photoJpegPlan(6400, 1, compact = true))
    }

    @Test fun invalidOrUnreasonablyLargeHeadersAreRejectedBeforeAllocation() {
        for ((width, height) in listOf(0 to 51, 52 to -1, Int.MAX_VALUE to 1, 30000 to 30000)) {
            assertTrue(runCatching { photoJpegPlan(width, height, compact = true) }.isFailure)
        }
    }
}
