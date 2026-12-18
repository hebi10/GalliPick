package com.hebi.gallipick.data

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class OriginalBackupTest {
    @Test fun uniqueNamesDoNotExposeOriginalPath() {
        val uuid = UUID.randomUUID()
        assertEquals("GP_${uuid}.jpg", backupName("../private.jpg", "image/jpeg", uuid))
        assertEquals("GP_${uuid}.mp4", backupName("x.mp4.exe", "video/mp4", uuid))
        assertFalse(backupName("한글/개인 사진.png", "image/png").contains("개인"))
        assertNotEquals(backupName("a.jpg", "image/jpeg"), backupName("a.jpg", "image/jpeg"))
    }
    @Test fun refusesActiveOrUnknownFormats() {
        assertTrue(runCatching { backupName("a.html", "text/html") }.isFailure)
        assertTrue(runCatching { backupName("a.svg", "image/svg+xml") }.isFailure)
    }
}
