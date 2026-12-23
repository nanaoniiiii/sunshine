package com.alkaidlab.sunshine.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainTaskRetentionPolicyTest {
    @Test fun hideOnlyWhileHostRetentionIsEnabledAndRunning() {
        assertTrue(MainTaskRetentionPolicy.shouldHide(true, true))
        assertFalse(MainTaskRetentionPolicy.shouldHide(true, false))
        assertFalse(MainTaskRetentionPolicy.shouldHide(false, true))
        assertFalse(MainTaskRetentionPolicy.shouldHide(false, false))
    }

    @Test fun onlyCurrentLauncherTaskMayBeHidden() {
        val main = "com.alkaidlab.sunshine.ui.MainActivity"
        assertTrue(MainTaskRetentionPolicy.isMainTask(17, 17, main, main))
        assertFalse(MainTaskRetentionPolicy.isMainTask(17, 19, main, main))
        assertFalse(MainTaskRetentionPolicy.isMainTask(17, 17, "VirtualDesktopActivity", main))
        assertFalse(MainTaskRetentionPolicy.isMainTask(17, 17, "BootCaptureActivity", main))
        assertFalse(MainTaskRetentionPolicy.isMainTask(17, 17, null, main))
    }
}
