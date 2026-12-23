package com.alkaidlab.sunshine.service

/** AudioPolicy routes by UID, not Activity/display. A UID present on both
 * displays must remain local; never capture the primary screen as a fallback. */
internal object VirtualAudioUidPolicy {
    data class Task(val displayId: Int, val uids: Set<Int>)
    fun select(tasks: List<Task>, displayId: Int, excluded: Set<Int>): Set<Int> {
        if (displayId <= 0) return emptySet()
        val virtual = tasks.filter { it.displayId == displayId }.flatMap { it.uids }.toSet()
        val elsewhere = tasks.filter { it.displayId != displayId }.flatMap { it.uids }.toSet()
        return virtual.filter { it % 100000 >= 10000 && it !in elsewhere && it !in excluded }.toSet()
    }
}
