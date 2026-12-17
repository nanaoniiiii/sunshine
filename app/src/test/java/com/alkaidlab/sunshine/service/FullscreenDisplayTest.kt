package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class FullscreenDisplayTest {
    @Test fun failedSizeRestoreStillRestoresRotationPolicyAndCapture() {
        val device = Display().apply { fixedRotation = true; angle = 1 }
        var syncs = 0
        val faulty = object : FullscreenDisplay.Backend by device {
            override fun setOverride(size: FullscreenDisplay.Size?): Boolean = error("Display command failed")
            override fun syncCapture(): Boolean { syncs++; return true }
        }
        assertFalse(FullscreenDisplay.restore(FullscreenDisplay.Snapshot(null, 0, autoRotate = true), faulty))
        assertFalse(device.fixedRotation)
        assertEquals(0 to true, device.rotations.last())
        assertEquals(1, syncs)
    }
    @Test fun rejectedPolicyStillResynchronizesTheActualCapture() {
        val device = Display()
        var syncs = 0
        val faulty = object : FullscreenDisplay.Backend by device {
            override fun setFixedRotation(enabled: Boolean) = false
            override fun syncCapture(): Boolean { syncs++; return true }
        }
        assertFalse(FullscreenDisplay.restore(FullscreenDisplay.Snapshot(null, 0), faulty))
        assertEquals(1, syncs)
        assertEquals(0 to false, device.rotations.last())
    }
    @Test fun recognizeAndroid13RotationCommandsFromHelp() {
        val help = "  user-rotation [-d DISPLAY_ID] [free|lock] [rotation]\n" +
            "  fixed-to-user-rotation [-d DISPLAY_ID] [enabled|disabled|default]\n"
        assertEquals("user-rotation", FullscreenDisplay.rotationCommand(help))
        assertEquals("fixed-to-user-rotation", FullscreenDisplay.rotationCommand(help, fixed = true))
    }
    @Test fun retainOlderRotationCommandsAndRejectHelpErrors() {
        val help = "  set-user-rotation [free|lock] [rotation]\n  set-fix-to-user-rotation [enabled|disabled]\n"
        assertEquals("set-user-rotation", FullscreenDisplay.rotationCommand(help))
        assertEquals("set-fix-to-user-rotation", FullscreenDisplay.rotationCommand(help, fixed = true))
        assertNull(FullscreenDisplay.rotationCommand("Unknown command: user-rotation"))
        assertNull(FullscreenDisplay.rotationCommand("  fixed-to-user-rotation [enabled|disabled]"))
    }
    private class Display : FullscreenDisplay.Backend {
        var overrideSize: FullscreenDisplay.Size? = null
        var angle = 0
        var syncWorks = true
        var commandWorks = true
        var fixedRotation = false
        var portraitActivity = false
        var onSet: () -> Unit = {}
        val rotations = mutableListOf<Pair<Int, Boolean>>()
        val commands = mutableListOf<FullscreenDisplay.Size?>()
        val sessions = linkedSetOf(101L, 202L)
        override fun snapshot() = FullscreenDisplay.Snapshot(overrideSize, angle, fixedRotation = fixedRotation)
        override fun rotation() = angle
        override fun setFixedRotation(enabled: Boolean): Boolean { fixedRotation = enabled; return true }
        override fun setRotation(rotation: Int, autoRotate: Boolean): Boolean {
            rotations += rotation to autoRotate
            angle = rotation
            return true
        }
        override fun setOverride(size: FullscreenDisplay.Size?): Boolean {
            commands += size
            overrideSize = size
            onSet()
            return commandWorks
        }
        override fun awaitDisplay(size: FullscreenDisplay.Size) = overrideSize?.let {
            FullscreenDisplay.baseSize(it, if (portraitActivity && !fixedRotation) 0 else angle) == size
        } == true
        override fun syncCapture() = syncWorks
    }
    @Test fun chooseDifferentClientsWithoutChangingTheirSessionIdentities() {
        val display = Display()
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { 101L in display.sessions }.applied)
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(1920, 1080), display) { 202L in display.sessions }.applied)
        assertEquals(setOf(101L, 202L), display.sessions)
        assertEquals(FullscreenDisplay.Size(1080, 1920), display.overrideSize)
    }
    @Test fun landscapeRotationUsesUnrotatedWmDimensions() {
        val display = Display().apply { angle = 1 }
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { true }.applied)
        assertEquals(FullscreenDisplay.Size(1440, 3168), display.overrideSize)
    }
    @Test fun staleButtonDoesNotChangeTheDisplay() {
        val display = Display()
        assertFalse(FullscreenDisplay.apply(FullscreenDisplay.Size(1920, 1080), display) { false }.applied)
        assertTrue(display.commands.isEmpty())
    }
    @Test fun clientDisconnectingDuringSwitchRestoresPhysicalDefault() {
        val display = Display().apply { onSet = { sessions.remove(101L) } }
        assertFalse(FullscreenDisplay.apply(FullscreenDisplay.Size(1920, 1080), display) { 101L in display.sessions }.applied)
        assertNull(display.overrideSize)
        assertEquals(setOf(202L), display.sessions)
    }
    @Test fun captureFailureRestoresTheExistingOverride() {
        val original = FullscreenDisplay.Size(1440, 3200)
        val display = Display().apply { overrideSize = original; syncWorks = false }
        assertFalse(FullscreenDisplay.apply(FullscreenDisplay.Size(1920, 1080), display) { true }.applied)
        assertEquals(original, display.overrideSize)
    }
    @Test fun shellFailureStillAttemptsRollback() {
        val display = Display().apply { commandWorks = false }
        assertFalse(FullscreenDisplay.apply(FullscreenDisplay.Size(1920, 1080), display) { true }.applied)
        assertEquals(listOf(FullscreenDisplay.Size(1080, 1920), null), display.commands)
    }
    @Test fun oemChangingRotationIsRecheckedBeforeSuccess() {
        val display = Display().apply { onSet = { angle = 0 } }
        // Simulate an OEM changing orientation despite the initial rotation lock.
        var first = true
        display.onSet = { if (first) { display.angle = 0; first = false } }
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { true }.applied)
        assertEquals(listOf(FullscreenDisplay.Size(1440, 3168), FullscreenDisplay.Size(3168, 1440)), display.commands)
    }
    @Test fun preserveOverrideAndRejectUnrecognizedWmOutput() {
        assertEquals(FullscreenDisplay.Size(1440, 3200), FullscreenDisplay.parseOverride("Physical size: 1440x3168\nOverride size: 1440x3200")?.override)
        assertNull(FullscreenDisplay.parseOverride("Physical size: 1440x3168")?.override)
        assertNull(FullscreenDisplay.parseOverride("Permission denied"))
    }
    @Test fun landscapeRequestOnPortraitPhoneUsesTheLongNaturalAxis() {
        val display = Display()
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { true }.applied)
        assertEquals(FullscreenDisplay.Size(1440, 3168), display.overrideSize)
        assertEquals(1 to false, display.rotations.first())
    }
    @Test fun failedSwitchRestoresRotationAsWellAsSize() {
        val display = Display().apply { syncWorks = false }
        assertFalse(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { true }.applied)
        assertEquals(0 to false, display.rotations.last())
    }
    @Test fun portraitActivityCannotOverrideChosenLandscape() {
        val display = Display().apply { portraitActivity = true }
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { true }.applied)
        assertTrue(display.fixedRotation)
    }
    @Test fun rollbackRestoresTheActivityOrientationPolicy() {
        val display = Display().apply { syncWorks = false }
        assertFalse(FullscreenDisplay.apply(FullscreenDisplay.Size(3168, 1440), display) { true }.applied)
        assertFalse(display.fixedRotation)
    }
    @Test fun idleRestoreRestoresSizeRotationAndPolicy() {
        val display = Display()
        val before = display.snapshot()
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(1920, 1080), display) { true }.applied)
        assertTrue(FullscreenDisplay.restore(before, display))
        assertNull(display.overrideSize)
        assertEquals(0, display.angle)
        assertFalse(display.fixedRotation)
    }
    @Test fun readOnlyThePhysicalDisplayPolicyNotTheCaptureDisplay() {
        assertEquals(true, FullscreenDisplay.parseFixedRotation("Display: mDisplayId=22\nmFixedToUserRotation=false\nDisplay: mDisplayId=0 stacks=3\nmFixedToUserRotation=true"))
        assertEquals(false, FullscreenDisplay.parseFixedRotation("Display: mDisplayId=0 stacks=3\nmFixedToUserRotation=false\nDisplay: mDisplayId=22\nmFixedToUserRotation=true"))
        assertNull(FullscreenDisplay.parseFixedRotation("Permission denied"))
    }

    @Test fun exactWindowManagerPoliciesRoundTripAndRejectAmbiguousDiagnostics() {
        for (policy in FullscreenDisplay.FixedRotationPolicy.entries) {
            assertEquals(policy, FullscreenDisplay.parseFixedRotationPolicy("  " + policy.token + "\r\n"))
        }
        for (output in listOf("", "true", "Permission denied", "default\nunknown", "0")) {
            assertNull(FullscreenDisplay.parseFixedRotationPolicy(output))
        }
        assertEquals(FullscreenDisplay.RotationSetting(true, null), FullscreenDisplay.parseRotationSetting("free\n"))
        assertEquals(FullscreenDisplay.RotationSetting(false, 3), FullscreenDisplay.parseRotationSetting("lock 3"))
        assertNull(FullscreenDisplay.parseRotationSetting("lock 4"))
        assertNull(FullscreenDisplay.parseRotationSetting("Error: lock 0"))
    }

    @Test fun sizeParserRetainsOemOverrideAndRejectsAnUnrestorableSnapshot() {
        val wmOutput = " Physical size : 1200 X 2608\r\n Override size : 1080 \u00d7 2400\r\n"
        val snapshot = checkNotNull(FullscreenDisplay.parseOverride(wmOutput))
        assertEquals(FullscreenDisplay.Size(1200, 2608), snapshot.physical)
        assertEquals(FullscreenDisplay.Size(1080, 2400), snapshot.override)
        assertNull(FullscreenDisplay.parseOverride("Physical size: 1200x2608\nOverride size: unavailable"))
        assertNull(FullscreenDisplay.parseOverride("Physical size: 0x2608"))
        assertNull(FullscreenDisplay.parseOverride("Physical size: 1200x2608\nPhysical size: 1920x1080"))
    }

    @Test fun landscape1440pRestoresOriginalOverrideAndExactDefaultPolicy() {
        val original = FullscreenDisplay.Size(1080, 2400)
        val display = Display().apply { overrideSize = original }
        val before = FullscreenDisplay.Snapshot(
            override = original, rotation = 0, physical = FullscreenDisplay.Size(1200, 2608),
            autoRotate = true, userRotation = 3, fixedRotationPolicy = FullscreenDisplay.FixedRotationPolicy.DEFAULT
        )
        val policies = mutableListOf<FullscreenDisplay.FixedRotationPolicy>()
        val backend = object : FullscreenDisplay.Backend by display {
            override fun snapshot() = before
            override fun setFixedRotationPolicy(policy: FullscreenDisplay.FixedRotationPolicy): Boolean {
                policies += policy
                return true
            }
        }
        assertTrue(FullscreenDisplay.apply(FullscreenDisplay.Size(2560, 1440), backend) { true }.applied)
        assertEquals(FullscreenDisplay.Size(1440, 2560), display.overrideSize)
        assertTrue(FullscreenDisplay.restore(before, backend))
        assertEquals(original, display.overrideSize)
        assertEquals(listOf(FullscreenDisplay.FixedRotationPolicy.DEFAULT), policies)
        assertEquals(3 to true, display.rotations.last())
    }

    @Test fun failedReadOrFailedRecoverySnapshotNeverMutatesDisplay() {
        val display = Display()
        var prepares = 0
        val unreadable = object : FullscreenDisplay.Backend by display {
            override fun snapshot(): FullscreenDisplay.Snapshot? = null
            override fun prepareMutation(before: FullscreenDisplay.Snapshot): Boolean {
                prepares++
                return true
            }
        }
        val requested = FullscreenDisplay.Size(2560, 1440)
        assertFalse(FullscreenDisplay.apply(requested, unreadable) { true }.applied)
        assertEquals(0, prepares)
        val unsaved = object : FullscreenDisplay.Backend by display {
            override fun prepareMutation(before: FullscreenDisplay.Snapshot): Boolean {
                prepares++
                return false
            }
        }
        assertFalse(FullscreenDisplay.apply(requested, unsaved) { true }.applied)
        assertEquals(1, prepares)
        assertTrue(display.rotations.isEmpty())
        assertTrue(display.commands.isEmpty())
        assertFalse(display.fixedRotation)
    }
}
