package com.bortho.sona.data

import com.bortho.sona.analysis.Beat
import org.junit.Assert.assertEquals
import org.junit.Test

class SongExtTest {
    /** 4/4 at 120 BPM: a bar every 2000 ms, downbeats at 0, 2000, 4000... up to 20 s. */
    private val beats = (0 until 40).map { Beat(timeMs = it * 500L, beatInBar = it % 4 + 1) }

    @Test fun barsBeforeGoesBackWholeBars() {
        assertEquals(4000L, beats.barsBefore(8000, 2))
        assertEquals(0L, beats.barsBefore(2000, 3))
    }

    @Test fun barsAfterGoesForwardWholeBars() {
        assertEquals(10000L, beats.barsAfter(8000, 1, 30_000))
        assertEquals(12000L, beats.barsAfter(8000, 2, 30_000))
        // A section end slightly off the downbeat still counts from that bar.
        assertEquals(10000L, beats.barsAfter(7980, 1, 30_000))
    }

    @Test fun barsAfterIsCappedAtSongEnd() {
        assertEquals(19_000L, beats.barsAfter(18_000, 4, 19_000))
        assertEquals(8000L, beats.barsAfter(8000, 0, 30_000))
    }

    @Test fun barsAfterWithoutTempoMapUsesTwoSecondsPerBar() {
        assertEquals(12_000L, emptyList<Beat>().barsAfter(8000, 2, 30_000))
        assertEquals(9000L, emptyList<Beat>().barsAfter(8000, 2, 9000))
    }
}
