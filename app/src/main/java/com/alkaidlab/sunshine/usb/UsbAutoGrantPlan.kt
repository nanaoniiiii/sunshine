package com.alkaidlab.sunshine.usb

/** Policy only. Android's current permission, not saved app state, is authoritative. */
internal object UsbAutoGrantPlan {
    data class Key(val name: String, val id: Int)
    data class Device(val key: Key, val supported: Boolean, val permitted: Boolean, val granted: Boolean)

    fun grants(enabled: Boolean, devices: List<Device>): List<Key> =
        if (!enabled) emptyList() else devices.filter { it.supported && it.permitted && !it.granted }.map { it.key }

    fun nextPermission(enabled: Boolean, foreground: Boolean, devices: List<Device>,
                       attempted: Set<Key>, pending: Key?): Key? =
        if (!enabled || !foreground || pending != null) null
        else devices.firstOrNull { it.supported && !it.permitted && it.key !in attempted }?.key
}