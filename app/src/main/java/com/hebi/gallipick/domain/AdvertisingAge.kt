package com.hebi.gallipick.domain

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal enum class AdvertisingAge {
    UNKNOWN, UNDER_19, ADULT,
}

internal fun classifyAdvertisingAge(input: String, today: LocalDate): AdvertisingAge? {
    if (input.length != 8 || input.any { it !in '0'..'9' }) return null
    val birthDate = try {
        LocalDate.parse(input, DateTimeFormatter.BASIC_ISO_DATE)
    } catch (_: DateTimeParseException) {
        return null
    }
    if (birthDate.year < 1 || birthDate.isAfter(today)) return null
    return if (birthDate.isAfter(today.minusYears(19))) AdvertisingAge.UNDER_19 else AdvertisingAge.ADULT
}
