package com.alkaidlab.sunshine.usb

import android.content.Context
import java.io.File

/** Device-local consent: never infer it from the old preference or Android backup. */
internal object UsbManagementConsent {
    private const val FILE_NAME = "usb-management.user-opt-in-v1"

    fun isEnabled(context: Context?): Boolean =
        context != null && isEnabledIn(context.noBackupFilesDir)

    fun setFromUser(context: Context, requested: Boolean): Boolean =
        setFromUserIn(context.noBackupFilesDir, requested)

    internal fun isEnabledIn(directory: File): Boolean =
        File(directory, FILE_NAME).isFile

    internal fun setFromUserIn(directory: File, requested: Boolean): Boolean {
        val marker = File(directory, FILE_NAME)
        if (requested) marker.createNewFile() else marker.delete()
        return isEnabledIn(directory) == requested
    }
}
