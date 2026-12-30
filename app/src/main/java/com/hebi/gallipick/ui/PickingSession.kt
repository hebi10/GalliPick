package com.hebi.gallipick.ui

import androidx.compose.runtime.*
import com.hebi.gallipick.domain.*

/** Lives in the activity ViewModel. Store decisions in Room only after an explicit save.
 * The queue, pending navigation and current cleanup candidates never enter saved state. */
internal class PickingSession {
    var visit by mutableStateOf(java.util.UUID.randomUUID().toString())
        private set
    var order by mutableStateOf<List<String>>(emptyList())
        private set
    var position by mutableIntStateOf(0)
        private set
    var reviewed by mutableStateOf<List<PhotoReviewEntry>>(emptyList())
        private set
    var included by mutableStateOf<Set<String>>(emptySet())
        private set
    var fromInbox by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
    var advance by mutableStateOf<Boolean?>(null)

    fun start(ids: List<String> = emptyList(), inbox: Boolean = false) {
        if (saving) return
        visit = java.util.UUID.randomUUID().toString()
        position = 0
        order = ids.distinct()
        reviewed = emptyList()
        included = emptySet()
        advance = null
        fromInbox = inbox
    }

    fun record(replaced: Set<String>, rows: List<PhotoReviewEntry>, added: Set<String>, moveOn: Boolean) {
        val former = reviewed.filter { it.groupId in replaced }.map { it.uri }.toSet()
        reviewed = reviewed.filterNot { it.groupId in replaced } + rows
        included = (included - former) + added
        advance = moveOn
    }

    fun next(valid: Set<String>): String? {
        while (position < order.lastIndex) {
            position++
            if (order[position] in valid) return order[position]
        }
        return null
    }
}
