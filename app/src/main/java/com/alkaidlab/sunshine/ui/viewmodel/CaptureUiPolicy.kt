package com.alkaidlab.sunshine.ui.viewmodel

enum class CaptureUiState { Checking, Preparing, Ready, NeedsConsent }

/** Dashboard policy, independent of the Android consent/foreground service flow. */
internal object CaptureUiPolicy {
    fun resolve(
        granted: Boolean,
        automaticEligible: Boolean,
        waitingForStartup: Boolean,
        preparing: Boolean,
    ): CaptureUiState = when {
        granted -> CaptureUiState.Ready
        !automaticEligible -> CaptureUiState.NeedsConsent
        preparing -> CaptureUiState.Preparing
        waitingForStartup -> CaptureUiState.Checking
        else -> CaptureUiState.NeedsConsent
    }
}
