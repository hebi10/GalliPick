package com.hebi.gallipick.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartClassificationTest {
    private val today = LocalDate.of(2026, 12, 17)
    private val photo = MediaItem(
        "content://images/1", 1, "external_primary", "IMG_1.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/Camera/", 128, 640, 480, 0, 1, 1, 1, volumeVersion = "volume-1",
    )

    private fun entry(text: String) =
        PhotoOcrEntry(photo.uri, photo.fingerprint, photo.volumeVersion, text, OcrResultStatus.SUCCESS)

    private fun classify(text: String) = smartCategories(photo, entry(text), today)

    @Test fun metadataDoesNotRequireOcrAndSupportsMoreThanOneCategory() {
        val screenshot = photo.copy(relativePath = "Pictures/KakaoTalk/", displayName = "Screen Shot-1.jpg")
        assertEquals(setOf(SmartCategory.MESSENGER, SmartCategory.SCREENSHOT),
            smartCategories(screenshot, null, today))
        val video = screenshot.copy(kind = MediaKind.VIDEO, relativePath = "Movies/Telegram/")
        assertEquals(setOf(SmartCategory.MESSENGER), smartCategories(video, entry("결제 영수증"), today))
        assertTrue(smartCategories(screenshot.copy(isTrashed = true), null, today).isEmpty())
        assertTrue(smartCategories(photo.copy(displayName = "online.jpg"), null, today).isEmpty())
    }

    @Test fun onlySuccessfulCurrentOcrCanClassifyText() {
        val original = entry("쿠폰 유효기간 2025-02-28")
        for (invalid in listOf(
            original.copy(status = OcrResultStatus.NO_TEXT), original.copy(status = OcrResultStatus.FAILED),
            original.copy(uri = "different"), original.copy(fingerprint = "old"), original.copy(volumeVersion = "old"),
        )) assertTrue(smartCategories(photo, invalid, today).isEmpty())
        assertTrue(smartCategories(photo.copy(volumeVersion = ""), original.copy(volumeVersion = ""), today).isEmpty())
        assertTrue(smartCategories(photo.copy(isTrashed = true), original, today).isEmpty())
    }

    @Test fun multipleHintsCanCoexistButAReceiptDateIsNotAnExpiry() {
        assertEquals(setOf(SmartCategory.DELIVERY, SmartCategory.RESERVATION, SmartCategory.PAYMENT),
            classify("배달 완료\n예약 번호\n결제 금액 2023-12-12"))
        assertEquals(setOf(SmartCategory.COUPON), classify("기프티콘 발급일 2024-02-29"))
        assertFalse(SmartCategory.EXPIRED in classify("만료일 2024-01-01"))
    }

    @Test fun onlyASingleValidPastCouponDeadlineIsMarked() {
        for (text in listOf(
            "기프티콘 유효 기간 : 2024.02.29까지",
            "모바일 상품권\n사용기한 2026년 12월 16일",
            "쿠폰 만료일 ２０２６-１２-１６",
        )) assertEquals(setOf(SmartCategory.COUPON, SmartCategory.EXPIRED), classify(text))

        for (text in listOf(
            "유효기간 2026/12/17", "유효기간 2026-12-18", "유효기간 2025.02.29",
            "유효기간 2026-12/16", "유효기간 26-12-16", "유효기간 2026-12-161",
            "유효기간 2026-12-16부터", "유효기간 2026-12-16 ~ 2027-01-10",
            "발급일 2026.12.01\n사용기한 2026.12.02", "유효기간 2026.12.02\n만료일 연장",
            "유효기간 2026.12.02 ~", "유효기간 2026.12.02\n기간 연장",
        )) assertEquals(text, setOf(SmartCategory.COUPON), classify("할인 쿠폰 $text"))
    }
}
