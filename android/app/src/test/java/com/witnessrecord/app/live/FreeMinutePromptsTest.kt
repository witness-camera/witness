package com.witnessrecord.app.live

import com.witnessrecord.app.live.RealtimeStatus.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FreeMinutePromptsTest {
    private fun decide(usedMinutes: Double, shown: Set<Prompt> = emptySet()) =
        FreeMinutePrompts.decide(usedMinutes * 60, shown)

    @Test fun nothingBelowFiveMinutes() {
        assertNull(decide(0.0).show)
        assertNull(decide(4.99).show)
    }

    @Test fun halfwayAtFiveMinutesOnce() {
        val first = decide(5.0)
        assertEquals(Prompt.HALFWAY, first.show)
        assertEquals(setOf(Prompt.HALFWAY), first.mark)
        assertNull(decide(7.0, shown = setOf(Prompt.HALFWAY)).show)
    }

    @Test fun usedAtTenMinutesOnceAndItCoversHalfway() {
        val first = decide(10.0)
        assertEquals(Prompt.USED, first.show)
        assertEquals(setOf(Prompt.USED, Prompt.HALFWAY), first.mark)
        assertNull(decide(10.0, shown = setOf(Prompt.USED, Prompt.HALFWAY)).show)
    }

    @Test fun usedStillShowsAfterHalfwayWasShown() {
        assertEquals(Prompt.USED, decide(10.0, shown = setOf(Prompt.HALFWAY)).show)
    }

    @Test fun overTheAllowanceCountsAsUsed() {
        assertEquals(Prompt.USED, decide(11.5).show)
    }
}
