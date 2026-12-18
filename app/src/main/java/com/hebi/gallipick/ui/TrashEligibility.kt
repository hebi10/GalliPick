package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.MediaItem

internal fun MediaItem.canTrash(): Boolean = !isFavorite && !isProtected
