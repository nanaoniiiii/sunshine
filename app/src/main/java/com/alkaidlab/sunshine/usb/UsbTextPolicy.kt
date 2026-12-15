package com.alkaidlab.sunshine.usb

internal object UsbTextPolicy {
    const val LIMIT = 64 * 1024
    fun validInput(streaming: Boolean, current: Boolean, text: String, hasSession: Boolean): Boolean =
        streaming && current && hasSession && text.isNotEmpty() && text.toByteArray(Charsets.UTF_8).size <= LIMIT

    fun mayPaste(enabled: Boolean, streaming: Boolean, current: Boolean, text: String, hasSession: Boolean): Boolean =
        enabled && validInput(streaming, current, text, hasSession)
}
