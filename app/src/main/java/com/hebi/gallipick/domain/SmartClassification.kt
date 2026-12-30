package com.hebi.gallipick.domain

import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class SmartCategory(val label: String) {
    MESSENGER("메신저"), SCREENSHOT("스크린샷"), DELIVERY("배달·배송"),
    RESERVATION("예약·예매"), PAYMENT("결제·영수증"), COUPON("쿠폰·상품권"),
    EXPIRED("만료 추정 쿠폰");

    val requiresOcr: Boolean get() = this != MESSENGER && this != SCREENSHOT

    fun searchFilter(scope: MediaFilter): MediaFilter = scope.copy(
        query = label, deviceOnly = true,
        kind = if (this == MESSENGER) scope.kind else MediaKind.PHOTO,
    )
}

internal enum class SmartPeriod(val label: String) {
    ALL("전체 기간"), THIS_WEEK("이번 주"), LAST_30_DAYS("최근 30일"),
}

internal enum class SmartType(val label: String) {
    ALL("사진·영상"), PHOTOS("사진 전체"), SCREENSHOTS("스크린샷"),
}

internal fun smartScopeFilter(
    period: SmartPeriod,
    type: SmartType,
    today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
): MediaFilter {
    val start = when (period) {
        SmartPeriod.ALL -> null
        SmartPeriod.THIS_WEEK -> today.minusDays(today.dayOfWeek.value.toLong() - 1)
        SmartPeriod.LAST_30_DAYS -> today.minusDays(29)
    }
    return MediaFilter(
        deviceOnly = true,
        kind = if (type == SmartType.ALL) null else MediaKind.PHOTO,
        category = if (type == SmartType.SCREENSHOTS) CleanupCategory.SCREENSHOT else null,
        fromDateMs = start?.atStartOfDay(zone)?.toInstant()?.toEpochMilli(),
        toDateMs = start?.let { today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1 },
    )
}

/** Files can display protected matches. The caller still applies its normal selection policy. */
internal fun SmartCategory.metadataFiles(items: List<MediaItem>, filter: MediaFilter): List<MediaItem> {
    if (requiresOcr) return emptyList()
    val today = LocalDate.now()
    return MediaQuery.apply(items.distinctBy { it.uri }, filter.copy(query = ""))
        .filter { this in smartCategories(it, null, today) }
}

internal data class SmartMatches(
    val eligible: List<MediaItem>,
    val total: Int,
    val protectedCount: Int,
)

internal data class SmartScopeResult(
    val groups: Map<SmartCategory, SmartMatches>,
    val summary: PhotoOcrSummary,
)

/** Read existing records only. Eligibility and visible matches have intentionally different scopes. */
internal suspend fun classifySmartScope(
    items: List<MediaItem>,
    eligible: List<MediaItem>,
    filter: MediaFilter,
    today: LocalDate,
    load: (suspend (List<String>) -> List<PhotoOcrEntry>)?,
    folderProtected: (MediaItem) -> Boolean = { false },
): SmartScopeResult {
    val context = currentCoroutineContext()
    val allowed = eligible.associateBy { it.uri }
    val candidates = SmartCategory.entries.associateWith { mutableListOf<MediaItem>() }
    val totals = IntArray(SmartCategory.entries.size)
    val protectedCounts = IntArray(SmartCategory.entries.size)
    var total = 0
    var indexed = 0
    var failures = 0
    val scoped = MediaQuery.apply(items.filterNot { it.isTrashed }.distinctBy { it.uri }, filter.copy(query = ""))
    for (batch in scoped.chunked(96)) {
        context.ensureActive()
        val photos = batch.filter { it.kind == MediaKind.PHOTO && it.sizeBytes > 0 && it.volumeVersion.isNotBlank() }
        total += photos.size
        val rows = if (load == null || photos.isEmpty()) emptyMap() else {
            PhotoOcrIndexPolicy.valid(photos, load(photos.map { it.uri }))
        }
        for (file in batch) {
            context.ensureActive()
            val row = rows[file.uri]
            when (row?.status) {
                OcrResultStatus.SUCCESS, OcrResultStatus.NO_TEXT -> indexed++
                OcrResultStatus.FAILED -> failures++
                null -> Unit
            }
            val protectedFile = file.isProtected || folderProtected(file)
            val selectable = !protectedFile && !file.isFavorite && file.sizeBytes > 0 && allowed[file.uri] == file
            for (category in smartCategories(file, row, today)) {
                totals[category.ordinal]++
                if (protectedFile) protectedCounts[category.ordinal]++
                if (selectable) candidates.getValue(category).add(file)
            }
        }
    }
    return SmartScopeResult(
        SmartCategory.entries.associateWith {
            SmartMatches(candidates.getValue(it), totals[it.ordinal], protectedCounts[it.ordinal])
        },
        PhotoOcrSummary(total, indexed, failures),
    )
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
