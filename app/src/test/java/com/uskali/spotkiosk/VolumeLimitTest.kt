package com.uskali.spotkiosk

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeLimitTest {
    @Test fun roundsDownToAStep() {
        assertEquals(9, VolumeLimit.step(15, 60))
        assertEquals(7, VolumeLimit.step(15, 50))
        assertEquals(15, VolumeLimit.step(15, 100))
    }

    @Test fun neverMutes() = assertEquals(1, VolumeLimit.step(3, 30))
}
