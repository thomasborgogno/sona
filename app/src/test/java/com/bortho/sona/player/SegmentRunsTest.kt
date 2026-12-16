package com.bortho.sona.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentRunsTest {
    @Test fun consecutiveSectionsAreJoined() {
        assertEquals(listOf(1..2, 4..4, 6..8), consecutiveRuns(listOf(1, 2, 4, 6, 7, 8)))
    }

    @Test fun unsortedInputAndEdgeCases() {
        assertEquals(listOf(0..1, 3..3), consecutiveRuns(listOf(3, 1, 0)))
        assertEquals(emptyList<IntRange>(), consecutiveRuns(emptyList()))
        assertEquals(listOf(5..5), consecutiveRuns(listOf(5)))
    }

    @Test fun runNames() {
        assertEquals("Strofa", runName(listOf("Strofa")))
        assertEquals("Strofa + Ritornello", runName(listOf("Strofa", "Ritornello")))
        assertEquals("Intro → Bridge (4 sezioni)", runName(listOf("Intro", "Strofa", "Ritornello", "Bridge")))
    }
}
