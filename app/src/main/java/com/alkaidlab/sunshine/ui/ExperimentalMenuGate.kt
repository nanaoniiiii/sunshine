package com.alkaidlab.sunshine.ui

import java.io.File

/** A discovery gate for settings, not an authentication boundary. */
internal object ExperimentalMenuGate {
    private const val MaxGapMs = 1500L
    private const val RequiredTaps = 7
    data class TapState(val count: Int = 0, val lastTapMs: Long? = null)

    fun tap(previous: TapState, nowMs: Long): TapState {
        val elapsed = previous.lastTapMs?.let { nowMs - it }
        val count = if (elapsed != null && elapsed in 0..MaxGapMs) previous.count + 1 else 1
        return TapState(count.coerceAtMost(RequiredTaps), nowMs)
    }
    fun shouldPrompt(state: TapState) = state.count == RequiredTaps
    fun accepts(password: String) = password == "000000"

    fun isUnlocked(noBackupDir: File) = marker(noBackupDir).isFile
    fun unlock(noBackupDir: File, password: String): Boolean {
        if (!accepts(password)) return false
        val file = marker(noBackupDir)
        return runCatching { file.createNewFile() || file.isFile }.getOrDefault(false)
    }

    private fun marker(dir: File) = File(dir, "experimental-menu-unlocked-v1")
}
