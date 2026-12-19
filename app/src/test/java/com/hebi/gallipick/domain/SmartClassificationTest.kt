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

    @Test fun explicitPaymentHintsStillWorkWithoutAnItemTable() {
        for (text in listOf("결제", "영 수 증", "승인 금액", "승인\n번호", "이체 완료")) {
            assertEquals(text, setOf(SmartCategory.PAYMENT), classify(text))
        }
    }

    // On-device OCR read each column separately and dropped the currency suffix on both totals.
    @Test fun cafeReceiptWithOrderDetailsAndDetachedTotal() {
        val text = "구름콩 카페\n상품명\n아메리카노\n카페라떼\n합계\n주문 내역\n주문 수량\n수량\n" +
            "1\n2\n금액\n감사합니다\n4,000\n9,000\n13,000\n3"
        assertEquals(setOf(SmartCategory.PAYMENT), classify(text))
    }

    @Test fun marketReceiptWithPurchaseDetailsAndNoisyColumns() {
        val text = "달빛동네마트\n상품명\n구매 내역\n2026-12-18 17:42\n햇살우유 900mL\n고소한 두부 300g\n" +
            "푸른 사과 4입\n우리쌀 크래커\n합계\n맑은 샘물 500mL\n상품수량\n수량\n1\nHNN\n2\n금액\n" +
            "3,200\n3,600\n4,900\n2, 100\n1,200\n7\n15,000\n이용해 주셔서 감사합니다."
        assertEquals(setOf(SmartCategory.PAYMENT), classify(text))
    }

    @Test fun itemizedOrderAlsoAcceptsSpacedLabelsAndWonWithoutThousandsSeparator() {
        val text = "배송 완료\n주 문 내 역\n상 품 명 수 량 금 액\n볼펜 1\n합 계 ８００ 원"
        assertEquals(setOf(SmartCategory.DELIVERY, SmartCategory.PAYMENT), classify(text))
    }

    @Test fun filenamesPricesAndIncompleteOrderTablesAreNotPaymentEvidence() {
        val namedReceipt = photo.copy(displayName = "카페_영수증.png")
        assertTrue(smartCategories(namedReceipt, entry("카페 메뉴"), today).isEmpty())
        for (text in listOf(
            "메뉴판\n아메리카노 4,000원\n카페라떼 4,500원",
            "장바구니\n상품명 수량 금액\n우유 1 2,500\n합계 2,500원",
            "구매 내역\n이번 달 합계 80,000원",
            "주문 내역\n상품명 수량 금액\n커피 1 4,000원",
            "구매 내역\n상품명 수량 금액\n합계 미정",
            "주문 내역\n상품명 수량 금액\n2026-12-18\n합계 2개",
            "주문 내역\n상품명 수량 금액\n합계 12,34",
        )) assertFalse(text, SmartCategory.PAYMENT in classify(text))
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
