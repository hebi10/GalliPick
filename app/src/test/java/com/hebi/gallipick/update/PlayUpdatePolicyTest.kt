package com.hebi.gallipick.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayUpdatePolicyTest {
    @Test fun activeWorkAndPlayProgressDoNotInterrupt() {
        assertNull(updatePrompt(UpdatePhase.FLEXIBLE, false, false, false, false))
        assertNull(updatePrompt(UpdatePhase.DOWNLOADING, true, false, false, false))
        assertNull(updatePrompt(UpdatePhase.UNAVAILABLE, true, false, false, false))
    }

    @Test fun availableUpdatesChooseTheSupportedAction() {
        assertEquals(UpdatePrompt.DOWNLOAD, updatePrompt(UpdatePhase.FLEXIBLE, true, false, false, false))
        assertEquals(UpdatePrompt.STORE, updatePrompt(UpdatePhase.STORE_ONLY, true, false, false, false))
    }

    @Test fun deferralAndDownloadCompletionAreIndependent() {
        assertNull(updatePrompt(UpdatePhase.FLEXIBLE, true, true, false, false))
        assertEquals(UpdatePrompt.INSTALL, updatePrompt(UpdatePhase.DOWNLOADED, true, true, false, false))
        assertNull(updatePrompt(UpdatePhase.DOWNLOADED, true, false, true, false))
        assertNull(updatePrompt(UpdatePhase.DOWNLOADED, false, false, false, false))
    }

    @Test fun anExplicitFailureCanBeRetried() {
        assertEquals(UpdatePrompt.DOWNLOAD, updatePrompt(UpdatePhase.FLEXIBLE, true, true, false, true))
    }
}
