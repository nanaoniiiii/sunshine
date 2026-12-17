package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.usb.UsbManagementConsent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UsbManagementConsentTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun openingSettingsDoesNotInheritAnOldOrRestoredEnabledPreference() {
        val noBackup = folder.newFolder("no_backup")
        folder.newFolder("shared_prefs").resolve("usb_management.xml")
            .writeText("<map><boolean name=\"enabled\" value=\"true\" /></map>")
        repeat(3) { assertFalse(UsbManagementConsent.isEnabledIn(noBackup)) }
        assertTrue(noBackup.listFiles().orEmpty().isEmpty())
    }

    @Test fun onlyUserChangesPersistOnThisInstallAndOffRemovesConsent() {
        val noBackup = folder.newFolder("no_backup")
        assertTrue(UsbManagementConsent.setFromUserIn(noBackup, true))
        assertTrue(UsbManagementConsent.isEnabledIn(noBackup))
        assertFalse(UsbManagementConsent.isEnabledIn(folder.newFolder("restored_no_backup")))
        assertTrue(UsbManagementConsent.setFromUserIn(noBackup, false))
        assertFalse(UsbManagementConsent.isEnabledIn(noBackup))
        assertTrue(UsbManagementConsent.setFromUserIn(noBackup, false))
    }
}
