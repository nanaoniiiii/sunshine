package com.alkaidlab.sunshine.service

import android.os.PowerManager

internal object HostRecoveryPolicy {
    fun waitForCooling(thermalStatus: Int): Boolean = thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    fun engineRetryDelay(failedAttempts: Int): Long = 300L shl failedAttempts.coerceIn(0, 5)
}
