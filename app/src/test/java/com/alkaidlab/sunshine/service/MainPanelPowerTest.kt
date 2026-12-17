package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class MainPanelPowerTest {
    @Test fun unavailableCapabilityDoesNotPoisonLaterCleanupOrBlanking() {
        var resolveCount = 0
        val changes = mutableListOf<Boolean>()
        val panel = MainPanelPower {
            if (++resolveCount == 1) throw NoSuchMethodException("missing platform API")
            val action: (Boolean) -> Unit = { on -> changes.add(on); Unit }
            action
        }

        assertThrows(NoSuchMethodException::class.java) { panel.blank() }
        assertFalse(panel.isBlanked)
        panel.restore()
        assertTrue(changes.isEmpty())
        panel.blank()
        assertTrue(panel.isBlanked)
        panel.restore()
        assertEquals(listOf(false, true), changes)
    }

    @Test fun platformRejectionDoesNotInventARestoreOperation() {
        val calls = mutableListOf<Boolean>()
        val panel = MainPanelPower {
            { on: Boolean -> calls.add(on); throw PanelPowerRequestRejected() }
        }

        assertThrows(PanelPowerRequestRejected::class.java) { panel.blank() }
        assertFalse(panel.isBlanked)
        panel.restore()
        assertEquals(listOf(false), calls)
    }

    @Test fun failedBlankAndCleanupPreserveOriginalErrorForLaterRetry() {
        var failRestore = true
        val blankError = IllegalStateException("off request failed")
        val restoreError = IllegalStateException("on request failed")
        val changes = mutableListOf<Boolean>()
        val panel = MainPanelPower {
            { on: Boolean ->
                changes.add(on)
                if (!on) throw blankError
                if (failRestore) throw restoreError
            }
        }

        assertSame(blankError, assertThrows(IllegalStateException::class.java) { panel.blank() })
        assertEquals(listOf(restoreError), blankError.suppressed.toList())
        assertFalse(panel.isBlanked)
        failRestore = false
        panel.restore()
        panel.restore()
        assertEquals(listOf(false, true, true), changes)
    }

    @Test fun reapplyAndRestoreUseTheOriginalPanelEvenIfResolutionChanges() {
        val changes = mutableListOf<Pair<Int, Boolean>>()
        var target = 7
        val panel = MainPanelPower {
            val startedOn = target
            val action: (Boolean) -> Unit = { on -> changes.add(startedOn to on); Unit }
            action
        }
        panel.blank()
        target = 9
        panel.reapplyBlank()
        panel.restore()
        assertFalse(panel.isBlanked)
        assertEquals(listOf(7 to false, 7 to false, 7 to true), changes)
    }

    @Test fun doesNotChooseAnArbitraryPanelWhenSeveralArePresent() {
        assertEquals(50L, MainPanelPower.physicalId(longArrayOf(54, 50), 50, "local:54"))
        assertEquals(50L, MainPanelPower.physicalId(longArrayOf(54, 50), null, "local:50"))
        assertEquals(54L, MainPanelPower.physicalId(longArrayOf(54), null, null))
        assertNull(MainPanelPower.physicalId(longArrayOf(54, 50), 55, "virtual:50"))
    }
}
