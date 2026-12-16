package com.alkaidlab.sunshine.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureUiPolicyTest {
    @Test fun startupAndRecoveryShowProgressInsteadOfConsent() {
        assertEquals(CaptureUiState.Checking, CaptureUiPolicy.resolve(false, true, true, false))
        assertEquals(CaptureUiState.Preparing, CaptureUiPolicy.resolve(false, true, true, true))
    }

    @Test fun existingCaptureWinsEvenWhenStartupStillPreparing() {
        assertEquals(CaptureUiState.Ready, CaptureUiPolicy.resolve(true, true, true, true))
        assertEquals(CaptureUiState.Ready, CaptureUiPolicy.resolve(true, false, false, false))
    }

    @Test fun failedRecoveryAndOrdinaryFirstRunCanRequestConsent() {
        assertEquals(CaptureUiState.NeedsConsent, CaptureUiPolicy.resolve(false, true, false, false))
        assertEquals(CaptureUiState.NeedsConsent, CaptureUiPolicy.resolve(false, false, true, false))
    }

    @Test fun cancelledConsentOrRevokedAuthorizationDoesNotLeaveProgressStuck() {
        assertEquals(CaptureUiState.NeedsConsent, CaptureUiPolicy.resolve(false, true, false, false))
        assertEquals(CaptureUiState.NeedsConsent, CaptureUiPolicy.resolve(false, false, true, true))
    }
}
