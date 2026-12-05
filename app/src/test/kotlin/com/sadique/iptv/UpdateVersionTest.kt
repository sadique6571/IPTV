package com.sadique.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateVersionTest {
    @Test fun correctedDeviceClockAllowsUpdateChecksToResume() {
        val day = 86_400_000L
        assertEquals(true, UpdateChecker.checkDue(day * 3, day))
        assertEquals(false, UpdateChecker.checkDue(day, day + 1))
        assertEquals(true, UpdateChecker.checkDue(day, day * 2))
        assertEquals(105L, UpdateChecker.parseVersionCode("v2.0.56.105"))
    }

    @Test fun readsBuildNumberFromReleaseTag() {
        assertEquals(45L, UpdateChecker.parseVersionCode("v2.0.45"))
    }

    @Test fun unusableTagsHaveNoBuildNumber() {
        for (tag in listOf("", "latest", "v2.0.", "v2.0.beta", "v2.0.99999999999999999999")) {
            assertNull(tag, UpdateChecker.parseVersionCode(tag))
        }
    }
}
