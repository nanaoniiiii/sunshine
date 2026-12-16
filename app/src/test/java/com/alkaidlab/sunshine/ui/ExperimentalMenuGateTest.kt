package com.alkaidlab.sunshine.ui

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExperimentalMenuGateTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlySeventhConsecutiveTapOpensPrompt() {
        var state = ExperimentalMenuGate.TapState()
        repeat(6) {
            state = ExperimentalMenuGate.tap(state, 100L * it)
            assertFalse(ExperimentalMenuGate.shouldPrompt(state))
        }
        assertTrue(ExperimentalMenuGate.shouldPrompt(ExperimentalMenuGate.tap(state, 600L)))
        assertEquals(1, ExperimentalMenuGate.tap(state, 2500L).count)
    }

    @Test fun correctPasswordPersistsInInstallScopeWithoutUnlockingAnotherInstall() {
        val first = temp.newFolder()
        assertFalse(ExperimentalMenuGate.isUnlocked(first))
        assertFalse(ExperimentalMenuGate.unlock(first, "00000"))
        assertFalse(ExperimentalMenuGate.unlock(first, "000001"))
        assertFalse(ExperimentalMenuGate.isUnlocked(first))
        assertTrue(ExperimentalMenuGate.unlock(first, "000000"))
        assertTrue(ExperimentalMenuGate.isUnlocked(first))
        assertFalse(ExperimentalMenuGate.isUnlocked(temp.newFolder()))
    }
}
