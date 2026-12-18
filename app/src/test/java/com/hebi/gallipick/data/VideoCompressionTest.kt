package com.hebi.gallipick.data

import org.junit.Assert.*
import org.junit.Test

class VideoCompressionTest {
    private val source = VideoDetails(3840, 2160, 12_000, true)

    @Test fun preservesAspectAndBoundsBothLandscapeAndPortrait() {
        assertEquals(VideoTarget(1280, 720, 2_500_000), compressionTarget(source, true))
        val portrait = source.copy(width = 2160, height = 3840)
        assertEquals(VideoTarget(1080, 1920, 5_000_000), compressionTarget(portrait, false))
        assertEquals(540, compressionTarget(source.copy(width = 5120), true).height)
    }

    @Test fun avoidsUpscalingAndRoundsDownToEvenDimensions() {
        assertEquals(VideoTarget(640, 480, 5_000_000),
            compressionTarget(source.copy(width = 641, height = 481), false))
        assertThrows(IllegalArgumentException::class.java) { compressionTarget(source.copy(width = 0), true) }
    }

    @Test fun rejectsMissingAudioTruncationRotationOrUpscaling() {
        val copy = source.copy(width = 1280, height = 720, durationMs = 11_990)
        assertTrue(videoCopyMatches(source, copy))
        assertTrue(videoCopyMatches(source.copy(audio = false), copy.copy(audio = false)))
        assertFalse(videoCopyMatches(source, copy.copy(audio = false)))
        assertFalse(videoCopyMatches(source, copy.copy(durationMs = 8_000)))
        assertFalse(videoCopyMatches(source, copy.copy(width = 720, height = 1280)))
        assertFalse(videoCopyMatches(copy, source))
    }
}
