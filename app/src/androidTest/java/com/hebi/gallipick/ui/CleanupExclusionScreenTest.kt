package com.hebi.gallipick.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CleanupExclusionScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun addingAndRemovingOnlyUpdatesRulesAfterConfirmation() {
        val context = object : ContextWrapper(compose.activity) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                super.getSharedPreferences("test_cleanup_exclusions", Context.MODE_PRIVATE)
        }
        context.getSharedPreferences("test_cleanup_exclusions", Context.MODE_PRIVATE).edit().clear().apply()
        val changes = mutableListOf<CleanupExclusions>()
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalContext provides context) {
                    CleanupExclusionScreen(AppUiState(), {}) { changes += it }
                }
            }
        }
        compose.onNodeWithText("확장자").performClick()
        compose.onNode(hasSetTextAction()).performTextInput(".DNG")
        compose.onNodeWithText("규칙 추가").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(setOf(ExclusionRule.extension("dng")), changes.single().rules)
            assertEquals(changes.single(), loadExclusions(context))
        }
        compose.onNodeWithText("해제").performScrollTo().performClick()
        compose.onNodeWithText("취소").performClick()
        compose.runOnIdle { assertEquals(1, changes.size) }
        compose.onNodeWithText("해제").performScrollTo().performClick()
        compose.onNodeWithText("해제 확인").performClick()
        compose.runOnIdle {
            assertEquals(2, changes.size)
            assertTrue(loadExclusions(context).rules.isEmpty())
        }
    }
}
