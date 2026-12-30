package com.hebi.gallipick

import android.app.Application
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.lifecycle.SavedStateHandle
import com.hebi.gallipick.data.MediaCachePolicy
import com.hebi.gallipick.domain.DuplicatePolicy
import com.hebi.gallipick.domain.CleanupRecovery
import com.hebi.gallipick.domain.CloudSpacePolicy
import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.domain.SimilarPhotoGroup
import com.hebi.gallipick.domain.TrashIdentity
import com.hebi.gallipick.ui.CleanupOperationResult
import com.hebi.gallipick.ui.CleanupResultStatus
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CloudDeviceCopyCheck(
    private val verify: suspend (MediaItem) -> Boolean,
    private val isCurrent: () -> Boolean,
) {
    // A cloud request is indivisible. Revalidation must never shrink it to an
    // apparently safe subset, even before showing the first confirmation.
    fun matches(expected: List<MediaItem>, current: List<MediaItem>): Boolean =
        expected.size in 1..5 && current.size == expected.size && expected.distinctBy { it.uri }.size == expected.size &&
            expected.indices.all { CloudSpacePolicy.sameOriginal(expected[it], current[it]) } && isCurrent()

    suspend fun verifyAll(items: List<MediaItem>): Boolean = try {
        matches(items, items) && items.all { item -> isCurrent() && verify(item) && isCurrent() }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }
}

internal data class TrashReview(
    val items: List<MediaItem>,
    val restore: Boolean,
    val excluded: Int,
    val safetyGroups: List<DuplicateGroup>,
    val similarSafetyGroups: List<SimilarPhotoGroup>,
    val survivors: List<MediaItem>,
    val keeperChoices: Map<String, String?>,
    val selectionSnapshot: Set<String>,
    val cloudCopy: CloudDeviceCopyCheck?,
) {
    val kept = survivors.distinctBy { it.uri }

    // Keep the original witnesses for all remaining groups, in the same order
    // proceed() checks them. Removing a candidate must not select a new keeper.
    fun withoutCandidate(uri: String): TrashReview? {
        if (restore || cloudCopy != null || uri !in selectionSnapshot || items.none { it.uri == uri } ||
            survivors.size != safetyGroups.size + similarSafetyGroups.size) return null
        val remaining = items.filterNot { it.uri == uri }
        val moving = remaining.mapTo(hashSetOf()) { it.uri }
        val exact = safetyGroups.indices.filter { i -> safetyGroups[i].items.any { it.uri in moving } }
        val similar = similarSafetyGroups.indices.filter { i ->
            similarSafetyGroups[i].photos.any { it.item.uri in moving }
        }
        val groups = exact.map { safetyGroups[it] }
        val retainedHashes = groups.mapTo(hashSetOf()) { it.hash }
        return copy(
            items = remaining,
            safetyGroups = groups,
            similarSafetyGroups = similar.map { similarSafetyGroups[it] },
            survivors = exact.map { survivors[it] } + similar.map { survivors[safetyGroups.size + it] },
            keeperChoices = keeperChoices.filterKeys { it in retainedHashes },
            selectionSnapshot = selectionSnapshot - uri,
        )
    }
}

internal fun uniqueReviewItems(items: List<MediaItem>): List<MediaItem>? {
    val byUri = linkedMapOf<String, MediaItem>()
    for (item in items) {
        val previous = byUri.put(item.uri, item)
        if (previous != null && previous != item) return null
    }
    return byUri.values.toList()
}

internal class TrashReviewCoordinator(
    private val vm: AppViewModel,
    private val savedState: SavedStateHandle,
    private val scope: CoroutineScope,
) {
    private val repository = vm.repository
    private val _pending = MutableStateFlow<TrashReview?>(null)
    val pending = _pending.asStateFlow()
    private val _result = MutableStateFlow(savedState.get<Bundle>(TRASH_RESULT)?.toTrashResult())
    val result = _result.asStateFlow()

    private var approval: TrashApproval? =
        savedState.get<ArrayList<String>>(TRASH_APPROVAL)?.let(::restoreTrashApproval)
    private var checking = false
    private var verifying = false
    private var reviewGeneration = 0L

    val hasActiveWork: Boolean
        get() = checking || verifying || approval != null || pending.value != null

    fun invalidateReview() {
        _pending.value = null
        reviewGeneration++
    }

    fun onSelectionChanged(selected: Set<String>) {
        val request = _pending.value ?: return
        if (!request.restore && request.cloudCopy == null && request.selectionSnapshot != selected) {
            invalidateReview()
            vm.showMessage("선택이 변경되어 확인창을 닫았습니다. 이동할 파일을 다시 확인해 주세요.")
        }
    }

    fun removeCandidate(uri: String) {
        val current = _pending.value ?: return
        if (vm.ui.value.selected != current.selectionSnapshot) {
            onSelectionChanged(vm.ui.value.selected)
            return
        }
        val reduced = current.withoutCandidate(uri) ?: return
        _pending.value = reduced
        vm.removeFileSelection(setOf(uri))
        vm.galleryCart.files.firstOrNull { it.uri == uri }?.let(vm.galleryCart::remove)
    }

    fun dismissReview() {
        _pending.value = null
    }

    fun dismissResult() {
        setResult(null)
    }

    fun review(
        items: List<MediaItem>,
        restore: Boolean,
        isResumed: () -> Boolean,
        cloudCopy: CloudDeviceCopyCheck? = null,
    ) {
        if (cloudCopy != null && (restore || !cloudCopy.matches(items, items))) {
            vm.showMessage("클라우드 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다.")
            return
        }
        if (items.isEmpty()) return
        if (checking || _pending.value != null || approval != null) {
            vm.showMessage("앞선 파일 확인 또는 Android 확인을 먼저 완료해 주세요.")
            return
        }
        val unique = uniqueReviewItems(items)
        if (unique == null) {
            vm.showMessage("같은 파일의 정보가 달라졌어요. 목록을 다시 확인해 주세요.")
            vm.refresh()
            return
        }
        if (unique.size > SelectionPolicy.MAX_SELECTION_SIZE) {
            vm.showMessage("한 번에 최대 500개까지 처리할 수 있습니다. 선택 수를 줄여 주세요.")
            return
        }
        setResult(null)
        val requiresSelection = !restore && cloudCopy == null
        val requested = if (requiresSelection) vm.selectedItemsForReview(unique) else unique
        val safetyGroups = if (restore) emptyList() else vm.selectionSafetyGroups(requested)
        val similarSafetyGroups = if (restore) emptyList() else vm.selectionSafetySimilarGroups(requested)
        val generation = reviewGeneration
        val selectionSnapshot = vm.ui.value.selected.toSet()
        val choices = safetyGroups.associate { it.hash to vm.ui.value.duplicateKeepers[it.hash] }
        checking = true
        scope.launch {
            try {
                val verified = revalidate(requested, restore)
                if (verified.isEmpty() || (similarSafetyGroups.isNotEmpty() && verified.size != requested.size) ||
                    cloudCopy?.matches(requested, verified) == false) {
                    vm.showMessage("처리할 파일이 없습니다. 파일 변경·접근 권한·즐겨찾기·보호 상태를 확인해 주세요.")
                    vm.refresh()
                    return@launch
                }
                val selectedUris = verified.mapTo(hashSetOf()) { it.uri }
                val kept = safetyGroups.map { group ->
                    val unselected = group.items.filterNot { it.uri in selectedUris }
                    val keeper = choices[group.hash] ?: if (unselected.isNotEmpty()) {
                        DuplicatePolicy.recommendedKeep(group.copy(items = unselected)).uri
                    } else return@map null
                    repository.confirmedSurvivingCopy(group, selectedUris, keeper)
                } + similarSafetyGroups.map { group ->
                    repository.confirmedSimilarSurvivor(group, selectedUris)
                }
                when {
                    !reviewIsCurrent(generation, isResumed) ->
                        vm.showMessage("접근 범위 확인 후 파일을 다시 선택해 주세요.")
                    cloudCopy?.matches(requested, verified) == false ->
                        vm.showMessage("클라우드 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다.")
                    requiresSelection && vm.ui.value.selected != selectionSnapshot ->
                        vm.showMessage("선택이 변경되었습니다. 이동할 파일을 다시 확인해 주세요.")
                    kept.any { it == null } || choices.any { (hash, uri) -> vm.ui.value.duplicateKeepers[hash] != uri } -> {
                        vm.showMessage("중복 묶음에는 변경되지 않은 사본이 한 개 이상 남아 있어야 합니다. 다시 검사하고 선택해 주세요.")
                        vm.refresh()
                    }
                    else -> _pending.value = TrashReview(
                        verified, restore, unique.size - verified.size, safetyGroups, similarSafetyGroups,
                        kept.filterNotNull(), choices, selectionSnapshot, cloudCopy,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.showMessage("파일 상태를 확인하지 못했습니다. 새로고침 후 다시 시도해 주세요.")
            } finally {
                checking = false
            }
        }
    }

    fun proceed(isResumed: () -> Boolean, launchPrompt: (List<MediaItem>, Boolean) -> Unit) {
        val request = _pending.value ?: return
        if (request.items.isEmpty()) return
        _pending.value = null
        val generation = reviewGeneration
        checking = true
        scope.launch {
            try {
                val cloudCopy = request.cloudCopy
                if (cloudCopy != null) {
                    vm.showMessage("클라우드에 보관된 원본을 확인하고 있습니다.")
                    if (!cloudCopy.verifyAll(request.items)) {
                        vm.showMessage("클라우드 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다.")
                        return@launch
                    }
                    vm.dismissMessage()
                }
                val internalFreeBefore = if (onlyPrimaryMedia(request.items.map { it.volume })) {
                    internalAvailableBytes()
                } else null
                val current = revalidate(request.items, request.restore)
                val selectedUris = current.mapTo(hashSetOf()) { it.uri }
                val survivorsValid = request.safetyGroups.withIndex().all { (index, group) ->
                    val expected = request.survivors[index]
                    val retained = repository.confirmedSurvivingCopy(group, selectedUris, expected.uri)
                    retained != null && MediaCachePolicy.sameVersion(expected, retained)
                } && request.similarSafetyGroups.withIndex().all { (index, group) ->
                    // The removed candidate is now unselected too. Check the exact
                    // survivor the user reviewed, even if that candidate sorts first.
                    val expected = request.survivors[request.safetyGroups.size + index]
                    val ordered = group.copy(photos = group.photos.sortedBy { it.item.uri != expected.uri })
                    val retained = repository.confirmedSimilarSurvivor(ordered, selectedUris)
                    retained != null && MediaCachePolicy.sameVersion(expected, retained)
                } && request.keeperChoices.all { (hash, uri) -> vm.ui.value.duplicateKeepers[hash] == uri }
                when {
                    !reviewIsCurrent(generation, isResumed) ->
                        vm.showMessage("파일 접근 상태가 변경되었습니다. 새로고침 후 다시 선택해 주세요.")
                    !request.restore && cloudCopy == null && vm.ui.value.selected != request.selectionSnapshot ->
                        vm.showMessage("선택이 변경되었습니다. 이동할 파일을 다시 확인해 주세요.")
                    !survivorsValid -> {
                        vm.showMessage("남겨 둘 중복 사본이 변경되거나 사라졌습니다. 다시 검사한 뒤 선택해 주세요.")
                        vm.refresh()
                    }
                    current.size != request.items.size -> {
                        if (!request.restore && cloudCopy == null) vm.clearSelection()
                        vm.showMessage("확인 중 파일 상태가 변경되었습니다. 새로고침 후 다시 선택해 주세요.")
                        vm.refresh()
                    }
                    cloudCopy?.matches(request.items, current) == false ->
                        vm.showMessage("클라우드 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다.")
                    else -> {
                        val approvalRequest = TrashApprovalRequest(
                            UUID.randomUUID().toString(), request.restore,
                            current.map { item ->
                                TrashIdentity(item.uri, item.id, item.volume, item.kind, item.sizeBytes, item.volumeVersion)
                            },
                            internalFreeBefore,
                        )
                        setApproval(TrashApproval.Awaiting(approvalRequest))
                        launchPrompt(current, request.restore)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                setApproval(null)
                vm.showMessage("Android 휴지통 요청을 시작하지 못했습니다. 파일과 접근 권한을 확인해 주세요.")
                val bytes = trashRequestBytes(request.items.map { it.sizeBytes })
                setResult(CleanupOperationResult.failed(request.restore, request.items.size, bytes))
            } finally {
                checking = false
            }
        }
    }

    fun onApprovalResult(approved: Boolean) {
        when (val decision = approval.decide(approved)) {
            TrashApprovalDecision.Ignore -> Unit
            is TrashApprovalDecision.Cancel -> {
                val request = decision.request
                setResult(CleanupOperationResult.cancelled(request.restore, request.identities.size, request.sizeBytes))
                setApproval(null)
                vm.dismissMessage()
                vm.refresh()
            }
            is TrashApprovalDecision.Verify -> {
                setApproval(decision.approval)
                resumeVerification()
            }
        }
    }

    fun resumeVerification() {
        val request = (approval as? TrashApproval.Verifying)?.request ?: return
        if (verifying) return
        verifying = true
        vm.clearSelection()
        setResult(null)
        vm.showMessage("Android 승인을 받았습니다. 실제 파일 상태를 확인하고 있습니다.")
        scope.launch {
            try {
                val restoreKeys = mutableSetOf<String>()
                val outcome = repository.inspectTrashOutcome(request.identities, request.restore) { moved ->
                    CleanupRecovery.key(moved)?.let(restoreKeys::add)
                }
                val result = CleanupOperationResult.verified(outcome, request.restore, request.identities.size, request.sizeBytes)
                val internalFreeAfter = if (outcome.completed > 0 && request.internalFreeBefore != null) {
                    internalAvailableBytes()
                } else null
                var historyId: String? = null
                if (result.completedCount > 0) {
                    try {
                        val saved = repository.recordConfirmedCleanup(
                            request.operationId, request.restore, request.identities.size, outcome, restoreKeys,
                        )
                        if (saved) {
                            if (!request.restore && restoreKeys.isNotEmpty()) historyId = request.operationId
                            vm.dismissMessage()
                        } else vm.showMessage("파일 처리는 확인되었지만 정리 기록을 저장하지 못했습니다.")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        vm.showMessage("파일 처리는 확인되었지만 정리 기록 저장에 실패했습니다.")
                    }
                } else {
                    vm.dismissMessage()
                }
                setResult(result.copy(
                    historyId = historyId,
                    internalFreeBefore = request.internalFreeBefore.takeIf { internalFreeAfter != null },
                    internalFreeAfter = internalFreeAfter,
                ))
                setApproval(null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                setResult(CleanupOperationResult.unknown(request.restore, request.identities.size, request.sizeBytes))
                setApproval(null)
                vm.showMessage("요청은 승인되었으나 결과를 확인하지 못했습니다. 파일 목록과 접근 권한을 확인해 주세요.")
            } finally {
                verifying = false
                vm.refresh()
            }
        }
    }

    private suspend fun internalAvailableBytes(): Long? = withContext(Dispatchers.IO) {
        try {
            val primary = vm.getApplication<Application>().getSystemService(StorageManager::class.java)
                ?.primaryStorageVolume ?: return@withContext null
            // Physical or adopted primary storage may not share the data partition shown on Home.
            if (!primary.isEmulated || primary.isRemovable || primary.uuid != null ||
                primary.state != Environment.MEDIA_MOUNTED) return@withContext null
            StatFs(Environment.getDataDirectory().path).availableBytes.takeIf { it >= 0L }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            null
        }
    }

    private suspend fun revalidate(items: List<MediaItem>, restore: Boolean): List<MediaItem> =
        if (restore) repository.revalidateForRestore(items) else repository.revalidate(items)

    private fun reviewIsCurrent(generation: Long, isResumed: () -> Boolean): Boolean =
        generation == reviewGeneration && repository.catalogReady.value && isResumed()

    private fun setApproval(value: TrashApproval?) {
        approval = value
        savedState[TRASH_APPROVAL] = value?.save()
    }

    private fun setResult(value: CleanupOperationResult?) {
        _result.value = value
        savedState[TRASH_RESULT] = value?.toSavedBundle()
    }

    private companion object {
        const val TRASH_APPROVAL = "trash-approval"
        const val TRASH_RESULT = "trash-result"
    }
}

private fun CleanupOperationResult.toSavedBundle() = Bundle().apply {
    putString("status", status.name)
    putBoolean("restore", restore)
    putInt("requested", requestedCount)
    putInt("completed", completedCount)
    putInt("unchanged", unchangedCount)
    putInt("unknown", unknownCount)
    putLong("requestedBytes", requestedBytes)
    putLong("completedBytes", confirmedCompletedBytes)
    historyId?.let { putString("historyId", it) }
    internalFreeBefore?.let { putLong("internalFreeBefore", it) }
    internalFreeAfter?.let { putLong("internalFreeAfter", it) }
}

private fun Bundle.toTrashResult(): CleanupOperationResult? {
    val status = CleanupResultStatus.entries.firstOrNull { it.name == getString("status") } ?: return null
    return CleanupOperationResult(
        status, getBoolean("restore"), getInt("requested"), getInt("completed"),
        getInt("unchanged"), getInt("unknown"), getLong("requestedBytes"), getLong("completedBytes"),
        internalFreeBefore = getLong("internalFreeBefore", -1L).takeIf { it >= 0L },
        internalFreeAfter = getLong("internalFreeAfter", -1L).takeIf { it >= 0L },
        historyId = getString("historyId")?.takeIf { it.isNotBlank() },
    )
}
