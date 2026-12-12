package com.hebi.gallipick.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText

internal fun galleryFile(name: String): SemanticsMatcher =
    (hasContentDescription(name) or hasText(name)) and hasClickAction()
