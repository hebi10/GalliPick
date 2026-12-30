package com.hebi.gallipick.ui

import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.GalliPickApplication
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.MediaRepository
import com.hebi.gallipick.data.PhotoAnalysisSession
import com.hebi.gallipick.data.ScanSession
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupAccessState
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupPhase
import com.hebi.gallipick.data.cloud.CloudBackupProgress
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudBackupTransport
import com.hebi.gallipick.data.cloud.CloudGallerySnapshot
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.CloudSubscriptionStorageUsage
import com.hebi.gallipick.data.cloud.CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES
import com.hebi.gallipick.data.cloud.VerifiedGalleryMatch
import com.hebi.gallipick.domain.MediaHasher
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingSession
import com.hebi.gallipick.data.cloud.productionBillingProduct
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoAnalysisPhase
import com.hebi.gallipick.domain.ScanPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReferenceNavigationFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val tabMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(label: String) = compose.onNode(tabMatcher and hasText(label))
    private fun screenTitle(label: String) = compose.onNode(hasText(label) and !tabMatcher)

    @Test fun storageGoalRequiresExplicitSelectionAndDropsStaleFiles() {
        val video = MediaItem("content://fixture/goal", 17, "external_primary", "trip.mp4", MediaKind.VIDEO,
            "video/mp4", "Movies/", 2L shl 30, 1920, 1080, 30000, 1, 2, 3, volumeVersion = "A")
        val state = mutableStateOf(AppUiState(access = MediaAccess.PARTIAL, catalogReady = true, items = listOf(video)))
        var submitted = emptyList<MediaItem>()
        compose.setContent { GalliPickTheme {
            StorageGoalScreen(state.value, {}, { submitted = it }, {}, {}, {})
        } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("1 GB").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("3 GB").performClick()
        compose.onNodeWithText("목표까지 1.0 GB 부족").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("이동 검토", substring = true).assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("trip.mp4 이동 후보 선택"))
        compose.onNodeWithContentDescription("trip.mp4 이동 후보 선택").performClick()
        compose.runOnIdle { assertTrue(submitted.isEmpty()) }
        compose.onNodeWithText("선택 1개 · 2.0 GB 이동 검토").performClick()
        compose.runOnIdle {
            assertEquals(listOf(video), submitted)
            state.value = state.value.copy(items = listOf(video.copy(volumeVersion = "B")))
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("이동 검토", substring = true).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("trip.mp4").assertDoesNotExist()
    }

    @Test fun cleanupRoutesOpenVideoReviewWithoutSelectingAnything() {
        val clip = MediaItem("content://fixture/local-video", 16, "external_primary", "short.mp4",
            MediaKind.VIDEO, "video/mp4", "Movies/", 8L shl 20, 640, 480, 6000, 1, 2, 3)
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = listOf(clip))
        val videos = mutableStateOf(false)
        compose.setContent { GalliPickTheme {
            if (videos.value) LargeVideoReviewScreen(state, { videos.value = false }, { error("Unrequested move") }, {})
            else CleanupScreen(state, onLargeVideos = { videos.value = true }, browse = {})
        } }
        compose.onNodeWithContentDescription("큰 동영상 검토 열기").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("이동 후보를 지정해 주세요").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertIsNotEnabled()
        compose.onNodeWithText("용량 상위 1개 · 8.0 MB").assertExists()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithContentDescription("큰 동영상 검토 열기").assertExists()
    }

    private fun saveRefreshHeaderScreenshot(name: String, refreshLabel: String) {
        val path = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val directory = File(path)
        check(directory.isDirectory || directory.mkdirs())
        val screen = compose.onNode(isRoot() and hasAnyDescendant(hasContentDescription(refreshLabel)))
        val image = screen.captureToImage().asAndroidBitmap()
        try {
            File(directory, "$name.png").outputStream().use { output ->
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun photoAnalysisControlErrorsLeaveDuplicateScanIntact() = runBlocking {
        val repository = (compose.activity.application as GalliPickApplication).repository
        val photoJobs = WorkManager.getInstance(repository.appContext)
            .getWorkInfosForUniqueWork(MediaRepository.PHOTO_WORK_NAME).get(5, TimeUnit.SECONDS)
        check(photoJobs.none { !it.state.isFinished }) { "An existing photo analysis job must not be interrupted by this test" }
        val dao = repository.dao
        val sql = repository.database.openHelper.writableDatabase
        val savedScan = dao.session()
        val savedPhoto = dao.photoAnalysisSession()
        val scan = ScanSession(token = "duplicate-fixture", phase = ScanPhase.RUNNING.name,
            completed = 2, total = 6, currentUri = "content://fixture/candidate")
        val photo = PhotoAnalysisSession(token = "photo-fixture", phase = PhotoAnalysisPhase.RUNNING.name,
            completed = 3, total = 9, skipped = 1)
        sql.execSQL("""
            CREATE TRIGGER reject_photo_control_transition BEFORE INSERT ON photo_analysis_session
            WHEN NEW.phase IN ('QUEUED', 'PAUSED')
            BEGIN SELECT RAISE(ABORT, 'photo control fixture'); END
        """.trimIndent())
        try {
            sql.execSQL("""
                CREATE TRIGGER preserve_prior_failed_photo_hashes BEFORE DELETE ON photo_perceptual_hash
                WHEN OLD.phash IS NULL
                BEGIN SELECT RAISE(ABORT, 'preserve prior photo analysis data'); END
            """.trimIndent())
            val controls = listOf(
                "start" to { repository.startPhotoAnalysis() },
                "resume" to { repository.resumePhotoAnalysis() },
                "pause" to { repository.pausePhotoAnalysis() },
            )
            for ((name, control) in controls) {
                dao.setSession(scan)
                dao.setPhotoAnalysisSession(photo)
                control()
                withTimeout(5_000) {
                    combine(repository.photoAnalysis, repository.scan) { photoState, scanState ->
                        photoState.phase == PhotoAnalysisPhase.FAILED || scanState.phase == ScanPhase.FAILED
                    }.first { it }
                }
                assertEquals(name, scan, dao.session())
                val failedPhoto = checkNotNull(dao.photoAnalysisSession())
                assertEquals(name, PhotoAnalysisPhase.FAILED.name, failedPhoto.phase)
                assertEquals(name, photo.completed, failedPhoto.completed)
                assertEquals(name, photo.total, failedPhoto.total)
                assertEquals(name, photo.skipped, failedPhoto.skipped)
                assertTrue(name, failedPhoto.token != photo.token)
            }
        } finally {
            sql.execSQL("DROP TRIGGER IF EXISTS preserve_prior_failed_photo_hashes")
            sql.execSQL("DROP TRIGGER reject_photo_control_transition")
            if (savedScan == null) sql.execSQL("DELETE FROM scan_session WHERE id = 1")
            else dao.setSession(savedScan)
            if (savedPhoto == null) sql.execSQL("DELETE FROM photo_analysis_session WHERE id = 1")
            else dao.setPhotoAnalysisSession(savedPhoto)
        }
    }

    @Test fun cloudManagementAppearsOnlyInItsOwnTab() {
        val vm = AppViewModel(compose.activity.application)
        val managementLabel = "클라우드 계정 관리 테스트"
        val accountBackend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(null)
            override suspend fun signIn(googleIdToken: String) = Unit
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val cloudConnection = CloudAccountConnection(
            session = CloudAccountSession(accountBackend),
            getGoogleIdToken = { error("The navigation test does not sign in") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { _, _ -> Text(managementLabel) },
                    cloudConnection = cloudConnection,
                )
            }
        }

        val brand = compose.onNodeWithText("갤러리픽")
        val globalRefresh = compose.onNodeWithContentDescription("새로고침")
        compose.onAllNodes(tabMatcher).assertCountEquals(5)
        brand.assertIsDisplayed()
        globalRefresh.assertDoesNotExist()

        tab("설정").performClick()
        screenTitle("설정").assertIsDisplayed()
        brand.assertDoesNotExist()
        globalRefresh.assertDoesNotExist()
        compose.onNodeWithText(managementLabel).assertDoesNotExist()
        tab("보관").performClick()
        tab("보관").assertIsSelected()
        screenTitle("보관").assertIsDisplayed()
        brand.assertDoesNotExist()
        globalRefresh.assertDoesNotExist()
        compose.onNodeWithText(managementLabel).assertIsDisplayed()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        tab("홈").assertIsSelected()
        brand.assertIsDisplayed()
        compose.onNodeWithText(managementLabel).assertDoesNotExist()

        tab("정리").performClick()
        screenTitle("정리").assertIsDisplayed()
        brand.assertDoesNotExist()
        globalRefresh.assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        tab("홈").assertIsSelected()

        tab("파일").performClick()
        screenTitle("파일").assertIsDisplayed()
        brand.assertDoesNotExist()
    }

    @Test fun homeShowsCloudStorageOnlyForTheAccountWithAnActiveStorageSubscription() {
        val vm = AppViewModel(compose.activity.application)
        val owner = CloudAccountIdentity("subscriber", null, null)
        val accountBackend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(owner)
            override suspend fun signIn(googleIdToken: String) = Unit
            override fun signOut() { account.value = null }
            override suspend fun clearGoogleState() = Unit
        }
        val cloudAccess = CloudBackupAccessState { accountBackend.account.value?.uid }
        val usageRevision = MutableStateFlow(0L)
        val product = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly"))
        val usedBytes = 2_000_000_000L
        val plan = CloudBillingPlan(
            enabled = true, backupAvailable = true, testPurchasesOnly = false,
            products = listOf(product), activeProductId = product.productId, activeBasePlanId = product.basePlanId,
            expiresAtMs = System.currentTimeMillis() + 600_000L, quotaBytes = product.quotaBytes,
            usedBytes = usedBytes, maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            backupObjectPrefix = CloudBackupNamespace.PRODUCTION.objectPrefix,
        )
        val updatedBytes = 3_000_000_000L
        val serverPlan = AtomicReference(plan)
        val storageReads = AtomicInteger()
        val overviewReads = AtomicInteger()
        val pendingOverview = AtomicReference<CompletableDeferred<Unit>?>(null)
        val connection = CloudAccountConnection(
            session = CloudAccountSession(accountBackend),
            backupTransport = CloudBackup(compose.activity, accountBackend.account, { accountBackend.account.value?.uid },
                { error("This test only reads the plan") }, CloudBackupTransport("https://fixture.invalid", emptySet()),
                productionAccess = cloudAccess, usageChanges = usageRevision),
            billing = object : CloudBilling {
                override fun open(uid: String): CloudBillingSession = object : CloudBillingSession {
                    override suspend fun loadPlan(): CloudBillingPlan {
                        storageReads.incrementAndGet()
                        return serverPlan.get().also { cloudAccess.observe(uid, it) }
                    }
                    override suspend fun loadOverviewPlan(): CloudBillingPlan {
                        storageReads.incrementAndGet()
                        overviewReads.incrementAndGet()
                        pendingOverview.get()?.await()
                        return serverPlan.get().let { current ->
                            val verifiedItems = if (current.usedBytes == updatedBytes) 3 else 2
                            current.copy(verifiedBytes = current.usedBytes, reservedBytes = 0L, verifiedMediaCount = verifiedItems)
                        }
                    }
                    override suspend fun load() = error("This test does not open checkout")
                    override suspend fun recover() = error("This test does not recover a purchase")
                    override suspend fun purchase(activity: Activity, offer: CloudBillingOffer) =
                        error("This test does not make a purchase")
                    override fun close() = Unit
                }
            },
            productionBackupAccess = cloudAccess,
            getGoogleIdToken = { error("The home storage test does not sign in") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {}, cloudContent = { _, _ -> }, cloudConnection = connection,
                    refreshCloudAccessInAppUi = false)
            }
        }
        compose.onNodeWithText("나중에").performScrollTo().performClick()
        val details = compose.onNodeWithContentDescription("저장공간 상세 보기")
        details.assert(hasStateDescription("접힘")).performScrollTo().performClick()
        details.assert(hasStateDescription("펼침"))
        compose.onNodeWithText("내부 저장공간", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("클라우드 저장공간").assertDoesNotExist()

        tab("파일").performClick()
        val filesRefresh = compose.onNodeWithContentDescription("새로고침")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        tab("홈").performClick()

        details.assert(hasStateDescription("펼침"))
        val checking = compose.onNodeWithText("클라우드 저장공간 확인 중")
        compose.runOnIdle { cloudAccess.beginPlanLookup(owner.uid) }
        checking.performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("클라우드 저장공간 사용률").assertDoesNotExist()
        compose.runOnIdle {
            cloudAccess.observe(owner.uid, plan)
            cloudAccess.endPlanLookup(owner.uid)
        }
        compose.onNodeWithText("클라우드 저장공간").performScrollTo().assertIsDisplayed()
        checking.assertDoesNotExist()
        val used = Formatter.formatShortFileSize(compose.activity, usedBytes)
        val quota = Formatter.formatShortFileSize(compose.activity, product.quotaBytes)
        compose.onNodeWithText("$used / $quota (20%)").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, storageReads.get()) }

        repeat(3) { visit ->
            tab("보관").performClick()
            compose.onNodeWithContentDescription("저장공간 상세 내역").performScrollTo().performClick()
            compose.onNodeWithText("일반 보관함의 검증 항목 2개").performScrollTo().assertIsDisplayed()
            val cloudRefresh = compose.onNodeWithContentDescription("저장공간 사용량 새로고침")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(filesRefresh, cloudRefresh)
            if (visit == 0) saveRefreshHeaderScreenshot("cloud-refresh-header", "저장공간 사용량 새로고침")
            compose.onNodeWithContentDescription("저장공간 상세 내역").performScrollTo().performClick()
            tab("홈").performClick()
            compose.onNodeWithText("$used / $quota (20%)").performScrollTo().assertIsDisplayed()
        }
        compose.runOnIdle {
            assertEquals(1, storageReads.get())
            assertEquals(1, overviewReads.get())
        }

        tab("정리").performClick()
        val pending = CompletableDeferred<Unit>()
        compose.runOnIdle {
            pendingOverview.set(pending)
            serverPlan.set(plan.copy(usedBytes = updatedBytes))
            usageRevision.value++
        }
        try {
            tab("홈").performClick()
            compose.waitUntil(timeoutMillis = 5_000) { connection.storageUsage.read.value?.refreshing == true }
            checking.performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("$used / $quota (20%)").performScrollTo().assertIsDisplayed()
        } finally {
            pendingOverview.set(null)
            pending.complete(Unit)
        }
        val updated = Formatter.formatShortFileSize(compose.activity, updatedBytes)
        compose.onNodeWithText("$updated / $quota (30%)").performScrollTo().assertIsDisplayed()
        checking.assertDoesNotExist()
        tab("보관").performClick()
        compose.onNodeWithContentDescription("저장공간 상세 내역").performScrollTo().performClick()
        compose.onNodeWithText("일반 보관함의 검증 항목 3개").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, storageReads.get()) }
        tab("홈").performClick()

        compose.runOnIdle { accountBackend.account.value = CloudAccountIdentity("other", null, null) }
        compose.onNodeWithText("클라우드 저장공간").assertDoesNotExist()
        compose.runOnIdle {
            cloudAccess.observe("other", plan.copy(activeProductId = null, activeBasePlanId = null, quotaBytes = 0L))
            cloudAccess.beginPlanLookup("other")
        }
        checking.assertDoesNotExist()
        compose.runOnIdle { cloudAccess.endPlanLookup("other") }
        compose.onNodeWithText("내부 저장공간", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun cloudGaugeCapsTheFillWhileShowingTheActualUsagePercentage() {
        val cloudStorage = mutableStateOf(CloudSubscriptionStorageUsage(0L, 10_000_000_000L, Long.MAX_VALUE))
        val deviceState = AppUiState(access = MediaAccess.FULL, totalStorageBytes = 128L, freeStorageBytes = 32L)
        compose.setContent {
            GalliPickTheme { HomeScreen(deviceState, {}, {}, {}, {}, cloudStorage = HomeCloudStorage(cloudStorage.value)) }
        }

        compose.onNodeWithContentDescription("클라우드 저장공간 사용률").assertDoesNotExist()
        compose.onNodeWithContentDescription("저장공간 상세 보기").assert(hasStateDescription("접힘"))
            .performScrollTo().performClick()
        val usages = listOf(
            Triple(0L, 0, 0f),
            Triple(1_300_000_000L, 13, 0.13f),
            Triple(10_000_000_000L, 100, 1f),
            Triple(12_000_000_000L, 120, 1f),
        )
        val cloudGauge = compose.onNodeWithContentDescription("클라우드 저장공간 사용률")

        for ((usedBytes, percent, fill) in usages) {
            compose.runOnIdle { cloudStorage.value = cloudStorage.value.copy(usedBytes = usedBytes) }
            compose.onNodeWithText("($percent%)", substring = true).performScrollTo().assertIsDisplayed()
            cloudGauge.performScrollTo().assertIsDisplayed().assert(
                SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(fill, 0f..1f)),
            )
        }
    }

    @Test fun signedInCloudOverviewShowsAccountFirstAndCheckoutReadiness() {
        val vm = AppViewModel(compose.activity.application)
        val accountName = "클라우드 테스트 계정"
        val accountBackend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity("test-user", accountName, null))
            override suspend fun signIn(googleIdToken: String) = Unit
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(accountBackend),
            billing = object : CloudBilling {
                override fun open(uid: String): CloudBillingSession = object : CloudBillingSession {
                    override suspend fun loadPlan() = CloudBillingPlan()
                    override suspend fun load() = error("The navigation test does not open checkout")
                    override suspend fun recover() = error("The navigation test does not restore purchases")
                    override suspend fun purchase(activity: Activity, offer: CloudBillingOffer) =
                        error("The navigation test does not make purchases")
                    override fun close() = Unit
                }
            },
            productionBackupAccess = CloudBackupAccessState { accountBackend.account.value?.uid },
            getGoogleIdToken = { error("The navigation test does not sign in") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { _, _ -> CloudAccountCard { CloudAccountSettings(connection, compose.activity) } },
                    cloudConnection = connection,
                )
            }
        }

        tab("보관").performClick()
        val account = compose.onNodeWithText(accountName).assertIsDisplayed()
        val accountTop = account.getUnclippedBoundsInRoot().top
        val storageTop = compose.onNodeWithText("저장공간 사용량").getUnclippedBoundsInRoot().top
        val billingTop = compose.onNodeWithTag("cloud-route-BILLING").getUnclippedBoundsInRoot().top
        assertTrue("Account should be above storage", accountTop < storageTop)
        assertTrue("Account should be above billing", accountTop < billingTop)
        compose.onNodeWithText("클라우드 요금제는 준비 중입니다.").performScrollTo().assertIsDisplayed()

        // External backup needs neither a subscription nor permission to see this entry.
        compose.onNodeWithText("외부 원본 백업 시작").performScrollTo().performClick()
        compose.onNodeWithContentDescription("보관으로 돌아가기").assertIsDisplayed().performClick()
        tab("보관").assertIsSelected()
        compose.onNodeWithText("외부 원본 백업 시작").performScrollTo().assertIsDisplayed()
    }

    @Test fun myCloudLibraryOpensFilesAtTheCloudLocation() {
        val vm = AppViewModel(compose.activity.application)
        val identity = CloudAccountIdentity("library-test", null, null)
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(identity)
            override suspend fun signIn(googleIdToken: String) = error("Fixture cannot sign in")
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val photoHash = "a".repeat(64)
        val videoHash = "b".repeat(64)
        val catalog = """
            {"result":{"items":[
                {"uploadId":"$photoHash-64","displayName":"library-photo.jpg","mimeType":"image/jpeg",
                 "sizeBytes":64,"sha256":"$photoHash","verifiedAtMs":1730000000000},
                {"uploadId":"$videoHash-128","displayName":"library-video.mp4","mimeType":"video/mp4",
                 "sizeBytes":128,"sha256":"$videoHash","verifiedAtMs":1730000000000}
            ]}}
        """.trimIndent()
        val remoteCatalog = AtomicReference(catalog)
        val waitingCatalog = AtomicReference<CountDownLatch?>()
        val transport = CloudBackupTransport("https://fixture.invalid", emptySet(), openConnection = { url, _ ->
            object : HttpsURLConnection(url) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getCipherSuite() = "fixture"
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates(): Array<Certificate>? = null
                override fun getResponseCode() = HttpURLConnection.HTTP_OK
                override fun getOutputStream() = ByteArrayOutputStream()
                override fun getInputStream(): java.io.InputStream {
                    if (url.path.endsWith("/listBackups")) waitingCatalog.get()?.await(15, TimeUnit.SECONDS)
                    return remoteCatalog.get().byteInputStream()
                }
            }
        })
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            backupTransport = CloudBackup(compose.activity, backend.account, { identity.uid }, { "fixture" }, transport),
            getGoogleIdToken = { error("Fixture cannot request Google credentials") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { route, _ -> Text("cloud-screen-" + route.name) },
                    cloudConnection = connection,
                )
            }
        }

        val location = compose.onNodeWithTag("files-source-filter")
        val previousFilter = vm.ui.value.filter
        val ordinaryFilter = MediaFilter(kind = MediaKind.PHOTO, query = "ordinary-file")
        try {
            compose.runOnIdle { vm.setFilter(ordinaryFilter) }
            tab("보관").performClick()
            compose.onNodeWithTag("cloud-route-LIBRARY").performScrollTo().performClick()
            tab("파일").assertIsSelected()
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "클라우드"))
            compose.onNodeWithText("cloud-screen-LIBRARY").assertDoesNotExist()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodes(galleryFile("library-video.mp4")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(galleryFile("library-photo.jpg")).assertExists()
            compose.onNode(galleryFile("library-video.mp4")).assertExists()
            compose.runOnIdle { assertEquals(ordinaryFilter, vm.ui.value.filter) }

            val refreshedVideo = "refreshed-library-video.mp4"
            remoteCatalog.set(catalog.replace("library-video.mp4", refreshedVideo))
            val refreshReady = CountDownLatch(1)
            waitingCatalog.set(refreshReady)
            val refresh = compose.onNodeWithContentDescription("새로고침")
            val refreshBounds = refresh.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            compose.onNodeWithContentDescription("기기와 클라우드 미디어 파일 목록").performTouchInput { swipeUp() }
            assertEquals(refreshBounds, refresh.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
            saveRefreshHeaderScreenshot("files-refresh-header", "새로고침")
            refresh.performClick()
            try {
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodesWithTag("cloud-catalog-loading").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("cloud-catalog-loading").assertIsDisplayed()
                compose.onNode(galleryFile("library-video.mp4")).assertExists()
            } finally {
                waitingCatalog.set(null)
                refreshReady.countDown()
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodes(galleryFile(refreshedVideo)).fetchSemanticsNodes().isNotEmpty()
            }
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "클라우드"))
            compose.onNode(galleryFile("library-video.mp4")).assertDoesNotExist()
            compose.onNodeWithTag("cloud-catalog-loading").assertDoesNotExist()

            compose.onNode(galleryFile(refreshedVideo)).performClick()
            compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
            tab("파일").assertDoesNotExist()
            compose.onNodeWithText("파일 상세").assertDoesNotExist()
            compose.onNodeWithText("세부정보").assertIsDisplayed().performClick()
            compose.onNodeWithText("파일 상세").assertIsDisplayed()
            compose.onNodeWithText("닫기").performClick()
            compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()

            val videoThumb = compose.onNodeWithContentDescription("축소판: $refreshedVideo")
            val photoThumb = compose.onNodeWithContentDescription("축소판: library-photo.jpg")
            videoThumb.assertIsSelected()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText("다시 연결").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("클라우드 동영상 버퍼링 또는 연결 중").assertDoesNotExist()
            val videoFirst = compose.onAllNodesWithText("1 / 2").fetchSemanticsNodes().isNotEmpty()
            compose.onNodeWithTag("media-gallery-pager").performTouchInput {
                if (videoFirst) swipeLeft() else swipeRight()
            }
            photoThumb.assertIsSelected()
            videoThumb.performClick()
            videoThumb.assertIsSelected()

            compose.onNodeWithContentDescription("뒤로").performClick()
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "클라우드"))
            compose.onNode(galleryFile("library-photo.jpg")).performClick()
            compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
            photoThumb.assertIsSelected()
            compose.onNodeWithText("파일 상세").assertDoesNotExist()
            compose.onNodeWithText("세부정보").performClick()
            compose.onNodeWithText("파일 상세").assertIsDisplayed()
            val detail = hasAnyAncestor(isDialog())
            compose.onNode(hasText("저장 위치") and detail).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("클라우드") and detail).assertIsDisplayed()
            compose.onNodeWithText("닫기").performClick()
            photoThumb.assertIsSelected()
            compose.onNodeWithContentDescription("뒤로").performClick()

            tab("홈").performClick()
            tab("파일").performClick()
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "전체"))
            compose.onNode(galleryFile(refreshedVideo)).assertDoesNotExist()
            compose.runOnIdle { assertEquals(ordinaryFilter, vm.ui.value.filter) }
        } finally {
            compose.runOnIdle { vm.setFilter(previousFilter) }
        }
    }

    @Test fun tappingDevicePhotoAndVideoOpensTheGalleryAndDetailsAreOptional() {
        val photoFile = File.createTempFile("gallery-photo-", ".jpg", compose.activity.cacheDir)
        val videoFile = File.createTempFile("gallery-video-", ".mp4", compose.activity.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                photoFile.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally {
                bitmap.recycle()
            }
            InstrumentationRegistry.getInstrumentation().context.assets.open("preview-baseline.mp4").use { input ->
                videoFile.outputStream().use { output -> input.copyTo(output) }
            }

            fun item(file: File, name: String, id: Long, kind: MediaKind, mimeType: String): MediaItem =
                MediaItem(Uri.fromFile(file).toString(), id, "viewer-test", name, kind, mimeType, "Pictures/",
                    file.length(), 160, 90, 0L, 0L, 0L, 0L)
            val photo = item(photoFile, "gallery-photo.jpg", 1L, MediaKind.PHOTO, "image/jpeg")
            val video = item(videoFile, "gallery-video.mp4", 2L, MediaKind.VIDEO, "video/mp4")
            val items = listOf(photo, video)
            compose.setContent {
                GalliPickTheme {
                    FilesScreenContent(
                        state = AppUiState(access = MediaAccess.FULL, items = items,
                            filtered = items, catalogReady = true),
                        wide = false, trash = {}, open = {}, requestAccess = {},
                        actions = FilesScreenActions(
                            setFilter = {}, selectAll = {}, toggleSelection = {}, clearSelection = {},
                            savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {},
                        ),
                    )
                }
            }

            compose.onNode(galleryFile(photo.displayName)).performClick()
            val gallery = compose.onNodeWithTag("media-gallery-pager")
            gallery.assertIsDisplayed()
            compose.onNodeWithText("파일 상세").assertDoesNotExist()
            val photoContent = "사진 미리보기: ${photo.displayName}"
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription(photoContent).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(photoContent).assertIsDisplayed()
            val photoThumbnail = compose.onNodeWithContentDescription("축소판: ${photo.displayName}")
            photoThumbnail.assertIsSelected()
            compose.onNodeWithText("세부정보").assertIsDisplayed().performClick()
            compose.onNodeWithText("파일 상세").assertIsDisplayed()
            compose.onNodeWithContentDescription("닫기").performClick()
            gallery.assertIsDisplayed()
            photoThumbnail.assertIsSelected()
            compose.onNodeWithContentDescription("뒤로").performClick()

            compose.onNode(galleryFile(video.displayName)).performClick()
            gallery.assertIsDisplayed()
            compose.onNodeWithText("파일 상세").assertDoesNotExist()
            compose.onNodeWithContentDescription("축소판: ${video.displayName}").assertIsSelected()
            val play = hasText("재생") and isEnabled()
            compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(play).assertIsDisplayed().performClick()
            val pause = hasText("일시정지") and isEnabled()
            compose.waitUntil(5_000) { compose.onAllNodes(pause).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(pause).performClick()
            compose.onNode(play).assertIsDisplayed()
            photoThumbnail.performClick().assertIsSelected()
        } finally {
            photoFile.delete()
            videoFile.delete()
        }
    }

    @Test fun cloudTabPlaysAVerifiedPairFromThePhoneByDefault() {
        val videoFile = File.createTempFile("paired-gallery-video-", ".mp4", compose.activity.cacheDir)
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("preview-baseline.mp4").use { input ->
                videoFile.outputStream().use { output -> input.copyTo(output) }
            }
            val uid = "paired-library-test"
            val video = MediaItem(Uri.fromFile(videoFile).toString(), 22L, "viewer-test", "paired.mp4",
                MediaKind.VIDEO, "video/mp4", "Movies/", videoFile.length(), 160, 90, 0L, 0L, 0L, 0L,
                generationModified = 1, volumeVersion = "paired-library-version")
            val sha256 = videoFile.inputStream().use { MediaHasher.sha256(it) }
            val cloud = CloudOriginal("$sha256-${video.sizeBytes}", video.displayName,
                video.mimeType, video.sizeBytes, sha256, 1730000000000)
            val proof = VerifiedGalleryMatch(uid, video.uri, video.fingerprint, video.volumeVersion, cloud.uploadId, sha256)
            val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity(uid, null, null))
            val backup = CloudBackup(compose.activity, account, { uid }, { error("The account is offline") },
                CloudBackupTransport("https://fixture.invalid", emptySet()))
            compose.setContent {
                GalliPickTheme {
                    FilesScreenContent(
                        state = AppUiState(access = MediaAccess.FULL, items = listOf(video),
                            filtered = listOf(video), catalogReady = true),
                        wide = false, trash = {}, open = {}, requestAccess = {},
                        actions = FilesScreenActions(
                            setFilter = {}, selectAll = {}, toggleSelection = {}, clearSelection = {},
                            savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {},
                        ),
                        cloudFiles = CloudFilesUiState(enabled = true, accountUid = uid, backup = backup,
                            snapshot = CloudGallerySnapshot(uid, listOf(cloud)), online = false,
                            verifiedMatches = listOf(proof)),
                        openedFromCloudLibrary = true,
                    )
                }
            }
            compose.onAllNodes(galleryFile(video.displayName)).assertCountEquals(1)
            compose.onNodeWithContentDescription("클라우드에 보관됨").assertIsDisplayed()
            compose.onNode(galleryFile(video.displayName)).performClick()
            compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
            val play = hasText("재생") and isEnabled()
            compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(play).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("일시정지").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("일시정지").assertIsDisplayed()
            compose.onNodeWithText("클라우드 원본 열기").performClick()
            compose.onNodeWithText("인터넷 연결이 필요합니다.").assertIsDisplayed()
            compose.onNodeWithText("기기 원본 열기").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(play).assertIsDisplayed()
            compose.onNodeWithContentDescription("뒤로").performClick()
        } finally {
            videoFile.delete()
        }
    }

    @Test fun manualBatchKeepsLargeVideoProgressWhenTheActivityIsRecreated() {
        val video = MediaItem(
            "content://media/external/video/media/19110", 19110L, "external_primary",
            "rotate-upload.mp4", MediaKind.VIDEO, "video/mp4", "Movies/",
            1_342_177_280L, 1920, 1080, 10_000L, 1730000000000, 1730000000000, 1730000000000,
        )
        val photo = video.copy(uri = "content://media/external/images/media/19111", id = 19111L,
            displayName = "next.jpg", kind = MediaKind.PHOTO, mimeType = "image/jpeg", sizeBytes = 1024L)
        val owner = CloudManualUploadOwner("recreation-fixture", CloudBackupNamespace.DEVELOPMENT)
        val progress = CloudBackupProgress(671_088_640L, video.sizeBytes)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            fun installUpload(): CloudManualUpload {
                val controller = AtomicReference<CloudManualUpload>()
                val installed = CountDownLatch(1)
                scenario.onActivity { activity ->
                    activity.setContent {
                        val upload = rememberCloudManualUpload(activity)
                        SideEffect {
                            controller.set(upload)
                            installed.countDown()
                        }
                    }
                }
                assertTrue("Upload controller was installed in the activity", installed.await(5, TimeUnit.SECONDS))
                return checkNotNull(controller.get())
            }

            val initial = installUpload()
            scenario.onActivity {
                assertTrue(initial.startBatch(owner, listOf(video, photo)) { item, onProgress, onPhase ->
                    seen += item.uri
                    if (item == video) {
                        onPhase(CloudBackupPhase.UPLOADING)
                        onProgress(progress)
                        release.await()
                    }
                    CloudBackupResult.VERIFIED
                })
                assertEquals(progress, initial.batchStateFor(owner)?.current?.progress)
            }

            scenario.recreate()
            val recreated = installUpload()
            scenario.onActivity {
                assertEquals(progress, recreated.batchStateFor(owner)?.current?.progress)
                assertEquals(listOf(video.uri), seen)
                release.complete(Unit)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(listOf(video.uri, photo.uri), seen)
                assertEquals(listOf(video, photo), recreated.batchStateFor(owner)?.outcomes?.map { it.item })
                assertEquals(false, recreated.batchStateFor(owner)?.running)
            }
        }
    }

    @Test fun longPressSelectionOffersCloudBackupAndKeepsPhoneCopies() {
        val local = MediaItem(
            "content://media/external/images/media/19001", 19001L, "external_primary",
            "batch-photo.jpg", MediaKind.PHOTO, "image/jpeg", "Pictures/",
            1024L, 100, 100, 0L, 1730000000000, 1730000000000, 1730000000000,
        )
        val second = local.copy(uri = "content://media/external/images/media/19002",
            id = 19002L, displayName = "second-photo.jpg")
        val items = listOf(local, second)
        val selected = mutableStateOf(emptySet<String>())
        val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity("owner", null, null))
        val backup = CloudBackup(compose.activity, account, { "owner" },
            { error("Closing the confirmation must not start a transfer") },
            CloudBackupTransport("https://fixture.invalid", emptySet()))
        compose.setContent {
            GalliPickTheme {
                Surface(Modifier.sizeIn(maxWidth = 420.dp, maxHeight = 850.dp).fillMaxSize()) {
                    FilesScreenContent(
                        state = AppUiState(access = MediaAccess.FULL, items = items,
                            filtered = items, selected = selected.value, catalogReady = true),
                        wide = false, trash = { error("Cloud backup must not trash phone copies") },
                        open = {}, requestAccess = {},
                        actions = FilesScreenActions(
                            setFilter = {}, selectAll = {}, toggleSelection = { selected.value = selected.value + it },
                            clearSelection = { selected.value = emptySet() }, savePreset = {}, deletePreset = {},
                            setProtected = { _, _ -> }, refresh = {},
                        ),
                        cloudFiles = CloudFilesUiState(enabled = true, accountUid = "owner",
                            backup = backup, detailAccess = DetailCloudAccess.READY,
                            accountEmail = "owner@example.test", unmetered = false),
                    )
                }
            }
        }
        compose.onNode(galleryFile(local.displayName)).assertIsDisplayed()
            .performTouchInput { longClick(durationMillis = 1100) }
        compose.onNodeWithContentDescription("${local.displayName} 선택").assertIsOn()
        compose.onNodeWithContentDescription("${second.displayName} 선택")
            .assertIsDisplayed().performClick().assertIsOn()
        compose.onNodeWithText("2개 선택").assertIsDisplayed()
        val selectionActions = hasAnyAncestor(hasTestTag("files-selection-actions"))
        compose.onNode(hasText("클라우드") and selectionActions).assertIsDisplayed().performClick()
        compose.onNodeWithText("파일 2개를 클라우드에 보관할까요?").assertIsDisplayed()
        compose.onNodeWithText("휴대폰에 있는 원본도 그대로 보관합니다.").assertIsDisplayed()
        compose.onNodeWithText("대상 계정 · owner@example.test").assertExists()
        compose.onNodeWithText("원본 크기 · 총 ${bytesLabel(local.sizeBytes + second.sizeBytes)}").assertExists()
        compose.onNodeWithText("촬영 위치 등 원본에 포함된 정보도 함께 보관합니다.").assertExists()
        compose.onNodeWithText("데이터 요금이 발생할 수 있는 네트워크입니다.").assertExists()
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithText("2개 선택").assertIsDisplayed()
        compose.onNode(hasText("해제") and selectionActions).performClick()
        compose.onNodeWithTag("files-selection-actions").assertDoesNotExist()
    }

    @Test fun localGalleryReturnsToTheCurrentFileAfterCatalogRefresh() {
        val first = MediaItem(
            "content://media/external/images/media/19101", 19101L, "external_primary",
            "refresh-first.jpg", MediaKind.PHOTO, "image/jpeg", "Pictures/",
            1024L, 100, 100, 0L, 1730000000000, 1730000000000, 1730000000000,
        )
        val second = first.copy(uri = "content://media/external/images/media/19102",
            id = 19102L, displayName = "refresh-second.jpg")
        val items = listOf(first, second)
        val ready = AppUiState(access = MediaAccess.FULL, items = items, filtered = items, catalogReady = true)
        val state = mutableStateOf(ready)
        val loading = ready.copy(items = emptyList(), filtered = emptyList(), loading = true, catalogReady = false)
        compose.setContent {
            GalliPickTheme {
                FilesScreenContent(
                    state = state.value, wide = false, trash = {}, open = {}, requestAccess = {},
                    actions = FilesScreenActions(
                        setFilter = {}, selectAll = {}, toggleSelection = {}, clearSelection = {},
                        savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {},
                    ),
                )
            }
        }

        compose.onNode(galleryFile(first.displayName)).performClick()
        compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
        compose.onNodeWithText("파일 상세").assertDoesNotExist()
        val secondThumbnail = compose.onNodeWithContentDescription("축소판: ${second.displayName}")
        secondThumbnail.performClick().assertIsSelected()

        compose.runOnIdle { state.value = loading }
        secondThumbnail.assertDoesNotExist()
        compose.runOnIdle { state.value = ready }
        secondThumbnail.assertIsSelected()

        compose.runOnIdle { state.value = loading }
        secondThumbnail.assertDoesNotExist()
        compose.runOnIdle { state.value = ready.copy(items = listOf(first), filtered = listOf(first)) }
        compose.onNodeWithTag("media-gallery-pager").assertDoesNotExist()
    }

    @Test fun dragSelectionUsesTheExactVerifiedFileAndClearsAfterAccessIsRemoved() {
        val application = compose.activity.application
        val resolver = application.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gallipick-drag-fixture.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/GalliPickTest")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                checkNotNull(resolver.openOutputStream(uri)).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                bitmap.recycle()
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)

            val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[AppViewModel::class.java] }
            compose.runOnIdle { vm.setAccess(MediaAccess.FULL); vm.refresh() }
            compose.waitUntil(timeoutMillis = 10_000) {
                val catalog = vm.ui.value
                catalog.catalogReady && !catalog.loading && catalog.items.any { it.uri == uri.toString() }
            }
            compose.runOnIdle {
                val current = vm.ui.value.items.single { it.uri == uri.toString() }
                vm.addFileSelection(listOf(current.copy(id = current.id + 1), current.copy(volumeVersion = "older")))
                assertTrue(vm.ui.value.selected.isEmpty())
                vm.addFileSelection(listOf(current))
                assertEquals(setOf(current.uri), vm.ui.value.selected)
                vm.removeFileSelection(setOf("content://fixture/other"))
                assertEquals(listOf(current), vm.selectedItemsForReview(listOf(current)))
                vm.removeFileSelection(setOf(current.uri))
                assertTrue(vm.ui.value.selected.isEmpty())
                vm.addFileSelection(listOf(current))
                assertEquals(setOf(current.uri), vm.ui.value.selected)
                vm.setAccess(MediaAccess.NONE)
                vm.addFileSelection(listOf(current))
                assertTrue(vm.ui.value.selected.isEmpty())
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun fourMainTabsAndCleanupDuplicateChildKeepBackAndSelectionCorrect() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {})
            }
        }

        assertEquals(listOf("홈", "정리", "파일", "설정"), visibleDestinations().map { it.title })
        compose.onAllNodes(tabMatcher).assertCountEquals(4)
        compose.onNode(tabMatcher and hasText("중복")).assertDoesNotExist()

        tab("정리").performClick()
        tab("정리").assertIsSelected()
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertIsDisplayed()
        compose.onNodeWithText("중복 정리").assertIsDisplayed()
        tab("정리").assertIsSelected()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertDoesNotExist()
        tab("정리").assertIsSelected()

        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        tab("파일").performClick()
        tab("파일").assertIsSelected()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertDoesNotExist()
    }

    @Test fun savedHistoryTrashReturnsToHistoryAndThenItsTab() {
        val vm = AppViewModel(compose.activity.application)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            GalliPickTheme { GalliPickApp(vm, {}, {}, {}, {}) }
        }

        tab("정리").performClick()
        compose.onNodeWithContentDescription("정리 기록 열기").performScrollTo().performClick()
        compose.onNodeWithText("휴지통·복원").performClick()
        screenTitle("휴지통").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        screenTitle("휴지통").assertIsDisplayed()
        tab("정리").assertIsSelected()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        screenTitle("정리 기록").assertIsDisplayed()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        screenTitle("정리").assertIsDisplayed()
        tab("정리").assertIsSelected()
    }

    @Test fun photoAnalysisIsChildOfCleanupAndBackReturnsWithoutFifthTab() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {})
            }
        }
        tab("정리").performClick()
        compose.onNodeWithText("분석").performScrollTo().performClick()
        compose.onNodeWithContentDescription("유사 사진 분석 열기")
            .performScrollTo().performClick()
        compose.onNodeWithTag("similar-analysis-status").assertExists()
        compose.onNodeWithText("비슷한 사진 찾기").assertExists()
        compose.onAllNodes(tabMatcher).assertCountEquals(4)
        tab("정리").assertIsSelected()
        compose.onNodeWithContentDescription("사진 분석 닫기").performClick()
        compose.onNodeWithContentDescription("유사 사진 분석 열기").assertExists()
        compose.onNodeWithTag("similar-analysis-status").assertDoesNotExist()
    }

    @Test fun homeDuplicateShortcutOpensCleanupChildWithoutReintroducingAFifthTab() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {})
            }
        }

        compose.onNodeWithText("나중에").performScrollTo().performClick()
        compose.onNodeWithText("사진·동영상 중복 찾기").assertDoesNotExist()
        compose.onNodeWithContentDescription("저장공간 상세 보기").assert(hasStateDescription("접힘"))
            .performScrollTo().performClick()
        compose.onNode(hasText("사진·동영상 중복 찾기") and hasClickAction())
            .performScrollTo().performClick()
        tab("정리").assertIsSelected()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertIsDisplayed()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().assertIsDisplayed()
        compose.onAllNodes(tabMatcher).assertCountEquals(4)
    }
}
