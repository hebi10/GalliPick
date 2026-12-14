package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.AdvertisingAge
import com.hebi.gallipick.domain.classifyAdvertisingAge
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertisingAgeTest {
    private val today = LocalDate.of(2026, 12, 14)

    @Test fun classifiesAgeOnTheNineteenthBirthday() {
        assertEquals(AdvertisingAge.ADULT, classifyAdvertisingAge("20071214", today))
        assertEquals(AdvertisingAge.UNDER_19, classifyAdvertisingAge("20071215", today))
    }

    @Test fun rejectsInvalidAndFutureDates() {
        for (input in listOf("", "20190229", "20261215", "2007-12-14", "00001214")) {
            assertNull(input, classifyAdvertisingAge(input, today))
        }
    }
}
