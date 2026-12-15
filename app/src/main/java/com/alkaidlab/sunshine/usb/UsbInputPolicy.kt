package com.alkaidlab.sunshine.usb

internal object UsbInputPolicy {
    fun mayRoute(enabled: Boolean, focused: Boolean, fromDisplay: Int, targetDisplay: Int): Boolean =
        enabled && focused && fromDisplay >= 0 && targetDisplay > 0 && fromDisplay != targetDisplay

    fun mayForwardDevice(external: Boolean, virtual: Boolean, vid: Int, pid: Int, attached: Set<Pair<Int, Int>>): Boolean =
        external && !virtual && (vid and 0xffff) != 0 && attached.any {
            (it.first and 0xffff) == (vid and 0xffff) && (it.second and 0xffff) == (pid and 0xffff)
        }
}
