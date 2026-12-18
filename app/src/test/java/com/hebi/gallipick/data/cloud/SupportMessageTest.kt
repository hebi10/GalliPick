package com.hebi.gallipick.data.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportMessageTest {
    @Test fun anonymousNeedsNoEmailWhileRepliesRequireOneAddress() {
        assertTrue(validSupportDraft("문의", null))
        assertTrue(validSupportDraft("문의", "user+2@example.org"))
        for (invalid in listOf("", "me@local", "a@x.org,b@x.org", "a@x.org\r\nBcc: bad", "a..b@x.org",
            ".bad@x.org", "bad.@x.org", "ok@-x.org", "a".repeat(65) + "@example.org")) {
            assertFalse(validSupportDraft("문의", invalid))
        }
    }

    @Test fun messageMustHaveContentAndFitTheServerLimit() {
        assertFalse(validSupportDraft(" \n\t", null))
        assertTrue(validSupportDraft("가".repeat(2000), null))
        assertFalse(validSupportDraft("가".repeat(2001), null))
    }
}
