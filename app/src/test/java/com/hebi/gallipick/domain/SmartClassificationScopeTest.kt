package com.hebi.gallipick.domain

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SmartClassificationScopeTest {
    private val today = LocalDate.of(2026, 12, 30)
    private val zone = ZoneId.of("Asia/Seoul")
    private val monday = LocalDate.of(2026, 12, 28).atStartOfDay(zone).toInstant().toEpochMilli()
    private val filter = smartScopeFilter(SmartPeriod.THIS_WEEK, SmartType.SCREENSHOTS, today, zone)
    private val seed = MediaItem(
        "p1", 1, "primary", "IMG_1.jpg", MediaKind.PHOTO, "image/jpeg", "Pictures/Screenshots/",
        1024, 1080, 1920, 0, monday, monday, monday, volumeVersion = "v1",
    )

    private fun entry(file: MediaItem, text: String = "결제") =
        PhotoOcrEntry(file.uri, file.fingerprint, file.volumeVersion, text, OcrResultStatus.SUCCESS)

    @Test fun screenshotBoundariesAreLocalAndSearchKeepsTheChosenScope() {
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val files = listOf(seed, seed.copy(uri = "previous", dateTakenMs = monday - 1),
            seed.copy(uri = "tomorrow", dateTakenMs = end), seed.copy(uri = "other", relativePath = "Camera/"))
        val forward = SmartCategory.PAYMENT.searchFilter(filter)
        assertEquals(monday, forward.fromDateMs)
        assertEquals(end - 1, forward.toDateMs)
        assertEquals(CleanupCategory.SCREENSHOT, forward.category)
        assertEquals(MediaKind.PHOTO, forward.kind)
        assertTrue(forward.deviceOnly)
        assertEquals(listOf(seed), SmartCategory.SCREENSHOT.metadataFiles(files, forward))
    }

    @Test fun protectedReceiptIsSearchableButNotEligibleAndTextNarrowsTheSelectedCategory() = runBlocking {
        val receipts = (1..9).map { seed.copy(uri = "p$it", id = it.toLong(), isProtected = it == 9) }
        val items = receipts + receipts.first() + seed.copy(uri = "other", relativePath = "DCIM/") +
            seed.copy(uri = "old", dateTakenMs = monday - 1) + seed.copy(uri = "trashed", isTrashed = true)
        val rows = items.distinctBy { it.uri }.map {
            entry(it, when (it.uri) {
                "p1" -> "구매 내역 상품명 수량 금액 합계 9,500원"
                "p2" -> "영수증"
                "p9" -> "승인금액"
                else -> "결제"
            })
        }
        val source = PhotoOcrSource(kotlinx.coroutines.flow.flowOf(rows.map { it.metadata() })) { uris ->
            rows.filter { it.uri in uris }
        }
        val result = classifySmartScope(items, receipts, filter, today, source.load)
        val payment = result.groups.getValue(SmartCategory.PAYMENT)
        assertEquals(8, payment.eligible.size)
        assertEquals(9, payment.total)
        assertEquals(1, payment.protectedCount)
        assertFalse(payment.eligible.any { it.uri == "p9" })
        assertEquals(PhotoOcrSummary(9, 9, 0), result.summary)
        val intent = SmartCategory.PAYMENT
        val index = PhotoOcrSearchIndex.prepare(items, rows.map { it.metadata() }, intent.searchFilter(filter), source.load)
        val found = index.search("", intent)
        assertEquals(receipts, found.items)
        assertTrue(found.items.last().isProtected)
        assertEquals(listOf(receipts[1]), index.search("영수증", intent).items)
        assertTrue(index.search(intent.label).items.isEmpty())
        assertTrue(index.search(intent.label, intent).items.isEmpty())
    }

    @Test fun failedOrUnindexedRowsAreNeverReportedAsSuccessfulEmptyAnalysis() = runBlocking {
        val files = (1..4).map { seed.copy(uri = "f$it") }
        val rows = listOf(
            entry(files[0]).copy(status = OcrResultStatus.NO_TEXT),
            entry(files[1]).copy(status = OcrResultStatus.FAILED),
            entry(files[2]).copy(fingerprint = "old"),
        )
        val partial = classifySmartScope(files, files, filter, today, { rows })
        assertEquals(PhotoOcrSummary(4, 1, 1), partial.summary)
        assertEquals(2, partial.summary.pendingCount)
        assertEquals(0, partial.groups.getValue(SmartCategory.PAYMENT).total)
        val before = classifySmartScope(files, files, filter, today, null)
        assertEquals(PhotoOcrSummary(4, 0, 0), before.summary)
        assertEquals(4, before.groups.getValue(SmartCategory.SCREENSHOT).total)
    }

    @Test fun metadataOnlyMessengerKeepsVideosAndFolderProtectionWithoutReadingOcr() = runBlocking {
        val all = smartScopeFilter(SmartPeriod.ALL, SmartType.ALL, today, zone)
        val video = seed.copy(uri = "movie", kind = MediaKind.VIDEO, relativePath = "Movies/Telegram/")
        val photo = seed.copy(relativePath = "Pictures/KakaoTalk/")
        val files = listOf(photo, video, seed.copy(uri = "trashed", isTrashed = true))
        val messenger = SmartCategory.MESSENGER
        val results = classifySmartScope(files, files, all, today, null) { it.uri == "movie" }
        val group = results.groups.getValue(messenger)
        assertEquals(listOf(photo), group.eligible)
        assertEquals(1, group.protectedCount)
        assertEquals(setOf(video, photo), messenger.metadataFiles(files, messenger.searchFilter(all)).toSet())
        assertTrue(SmartCategory.PAYMENT.metadataFiles(files, all).isEmpty())
    }
}
