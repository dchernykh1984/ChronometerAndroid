package com.dchernykh.chronometer.io

import org.junit.Assert.assertEquals
import org.junit.Test

class SidecarTest {
    @Test
    fun namesTheDeviceItsPriorityItsStreamAndItsPoint() {
        assertEquals(
            "device_id=6f0e-1\npriority=7\nstream=crossings\npoint=2\n",
            Sidecar.text("6f0e-1", 7, 2),
        )
    }

    @Test
    fun theIdIsTrimmedWithoutHashesAndLineBreaksOfAnyKind() {
        // Every separator the generator's reader splits a line on (Python's splitlines()).
        val breaks = listOf(10, 13, 11, 12, 28, 29, 30, 133, 8232, 8233).map { it.toChar() }.joinToString("")
        val text = Sidecar.text("  a#b${breaks}c  ", 50, 0)
        assertEquals("device_id=abc", text.lines().first())
    }

    @Test
    fun theIdIsCutToTheSixtyFourTheGeneratorReads() {
        val text = Sidecar.text("x".repeat(70), 50, 0)
        assertEquals("device_id=" + "x".repeat(64), text.lines().first())
    }

    @Test
    fun anIdWithNothingLeftNamesNone() {
        assertEquals("priority=50\nstream=crossings\npoint=0\n", Sidecar.text(" # ", 50, 0))
    }
}
