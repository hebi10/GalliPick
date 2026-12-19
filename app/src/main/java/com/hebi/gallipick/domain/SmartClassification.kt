package com.hebi.gallipick.domain

import java.time.DateTimeException
import java.time.LocalDate

internal enum class SmartCategory(val label: String) {
    MESSENGER("메신저"), SCREENSHOT("스크린샷"), DELIVERY("배달·배송"),
    RESERVATION("예약·예매"), PAYMENT("결제·영수증"), COUPON("쿠폰·상품권"),
    EXPIRED("만료 추정 쿠폰"),
}

private val messenger = Regex(
    """카카오톡|카톡|텔레그램|왓츠앱|kakao[ _.-]*talk|telegram|whatsapp|(?:^|[/ _.-])(?:line|signal|messenger|라인)(?:$|[/ _.-])""",
    RegexOption.IGNORE_CASE,
)
private val whitespace = Regex("""\s+""")
private val delivery = Regex("배달|배송|운송장|택배|요기요|쿠팡이츠|배민")
private val reservation = Regex("예약|예매|탑승권|승차권|바우처")
private val payment = Regex("결제|영수증|승인금액|승인번호|이체완료")
private val receiptPrice = Regex("""[0-9][ \t]*원|(?<![0-9,])[0-9]{1,3}(?:,[ \t]*[0-9]{3}){1,4}(?=\s|$)""")
private val coupon = Regex("쿠폰|기프티콘|기프티쇼|상품권|교환권|금액권|coupon")

// OCR can read the table column by column and omit 원. Keep number boundaries when checking prices.
private fun isItemizedReceipt(compact: String, normalized: String): Boolean =
    ("주문내역" in compact || "구매내역" in compact) &&
        "상품명" in compact && "수량" in compact && "금액" in compact && "합계" in compact &&
        receiptPrice.containsMatchIn(normalized)

/** Local hints for review only. A category never grants permission to move a file. */
internal fun smartCategories(file: MediaItem, ocr: PhotoOcrEntry?, today: LocalDate): Set<SmartCategory> = buildSet {
    if (file.isTrashed) return@buildSet
    if (messenger.containsMatchIn(file.relativePath) || messenger.containsMatchIn(file.displayName)) {
        add(SmartCategory.MESSENGER)
    }
    if (CleanupCategory.SCREENSHOT.matches(file)) add(SmartCategory.SCREENSHOT)
    if (file.kind != MediaKind.PHOTO || file.sizeBytes <= 0 || ocr == null || ocr.uri != file.uri ||
        ocr.status != OcrResultStatus.SUCCESS || !file.matchesOcr(ocr.fingerprint, ocr.volumeVersion)
    ) return@buildSet

    val normalized = PhotoOcrIndexPolicy.normalized(ocr.recognizedText)
    val compact = normalized.replace(whitespace, "")
    if (delivery.containsMatchIn(compact)) add(SmartCategory.DELIVERY)
    if (reservation.containsMatchIn(compact)) add(SmartCategory.RESERVATION)
    if (payment.containsMatchIn(compact) || isItemizedReceipt(compact, normalized)) add(SmartCategory.PAYMENT)
    if (coupon.containsMatchIn(compact)) {
        add(SmartCategory.COUPON)
        // The worker caps stored OCR at 20,000 characters. A second date could have been truncated.
        if (ocr.recognizedText.length < 20_000 && couponDeadline(normalized)?.isBefore(today) == true) {
            add(SmartCategory.EXPIRED)
        }
    }
}

private val deadlineLabel = Regex("""유효\s*기간|유효\s*기한|사용\s*기한|사용\s*기간|만료\s*일(?:자)?|유효\s*일자""")
private val possibleDate = Regex("""(?<![0-9])(?:[0-9]{2}|[0-9]{4})\s*[년./-]\s*[0-9]{1,2}\s*[월./-]\s*[0-9]{1,2}|(?<![0-9])20[0-9]{6}(?![0-9])""")
private val numericDeadline = Regex("""(20[0-9]{2})\s*([./-])\s*([0-9]{1,2})\s*\2\s*([0-9]{1,2})""")
private val koreanDeadline = Regex("""(20[0-9]{2})\s*년\s*([0-9]{1,2})\s*월\s*([0-9]{1,2})\s*일""")
private val ambiguousPeriod = Regex("""부터|연장|재발급|변경|무제한|기한\s*없음""")

private fun couponDeadline(text: String): LocalDate? {
    val label = deadlineLabel.findAll(text).singleOrNull() ?: return null
    if (possibleDate.findAll(text).singleOrNull() == null || ambiguousPeriod.containsMatchIn(text)) return null
    val line = text.substring(label.range.last + 1)
        .trimStart { it.isWhitespace() || it == ':' || it == '~' }
        .lineSequence().first().trim().removeSuffix("까지").trimEnd()
    val numeric = numericDeadline.matchEntire(line)?.groupValues
    val korean = koreanDeadline.matchEntire(line)?.groupValues
    return try {
        when {
            numeric != null -> LocalDate.of(numeric[1].toInt(), numeric[3].toInt(), numeric[4].toInt())
            korean != null -> LocalDate.of(korean[1].toInt(), korean[2].toInt(), korean[3].toInt())
            else -> null
        }
    } catch (_: DateTimeException) {
        null
    }
}
