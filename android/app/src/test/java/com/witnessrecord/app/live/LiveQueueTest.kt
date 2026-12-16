package com.witnessrecord.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveQueueTest {
    private fun item(seq: Int, init: Boolean = false) =
        LiveQueue.Item(seq, init, null, 2.0, "h$seq", "p", "t", "sig")

    @Test fun theInitSegmentGoesFirstAndHoldsMediaBehindIt() {
        val q = LiveQueue(maxInFlight = 1)
        q.add(item(1)); q.add(item(0, init = true)); q.add(item(2))
        assertEquals(0, q.next()?.seq)
        // The init is in flight: nothing else may start until it is through.
        assertNull(q.next())
    }

    @Test fun afterTheInitTheNewestGoesThenTheBacklogOldestFirst() {
        val q = LiveQueue(maxInFlight = 1)
        (0..4).forEach { q.add(item(it, init = it == 0)) }
        assertEquals(0, q.next()?.seq); q.delivered(0)
        assertEquals(4, q.next()?.seq); q.delivered(4)
        assertEquals(1, q.next()?.seq); q.delivered(1)
        assertEquals(2, q.next()?.seq); q.delivered(2)
        assertEquals(3, q.next()?.seq); q.delivered(3)
        assertNull(q.next())
        assertTrue(q.isEmpty)
    }

    @Test fun twoUploadsAtMostAreInFlight() {
        val q = LiveQueue()
        q.add(item(0, init = true)); q.delivered(q.next()!!.seq)
        q.add(item(1)); q.add(item(2)); q.add(item(3))
        assertEquals(3, q.next()?.seq)
        assertEquals(1, q.next()?.seq)
        assertNull(q.next())
    }

    @Test fun aFailedSegmentComesBackWithAnAttemptCounted() {
        val q = LiveQueue(maxInFlight = 1)
        q.add(item(1))
        val again = q.failed(q.next()!!)
        assertEquals(1, again.attempts)
        assertEquals(1, q.next()?.seq)
    }

    @Test fun backoffStepsOneTwoFourEight() {
        val q = LiveQueue()
        val waits = (1..6).map { q.backoffSeconds(item(1).let { base -> (1..it).fold(base) { acc, _ -> acc.retried() } }) }
        assertEquals(listOf(1.0, 2.0, 4.0, 8.0, 8.0, 8.0), waits)
    }

    @Test fun healthFollowsTheBacklog() {
        val q = LiveQueue()
        assertEquals(LiveQueue.Health.GOOD, q.health())
        (1..3).forEach { q.add(item(it)) }
        assertEquals(LiveQueue.Health.SLOW, q.health())
        (4..8).forEach { q.add(item(it)) }
        assertEquals(LiveQueue.Health.BACKLOG, q.health())
    }

    @Test fun anInitDoesNotCountAsBacklog() {
        val q = LiveQueue()
        q.add(item(0, init = true)); q.add(item(1))
        assertEquals(LiveQueue.Health.GOOD, q.health())
    }

    @Test fun whenTheAllowanceRunsOutMediaIsDroppedButAnInitIsKept() {
        val q = LiveQueue()
        q.add(item(0, init = true)); q.add(item(1)); q.add(item(2))
        q.dropMedia()
        assertEquals(0, q.next()?.seq)
        assertNull(q.next())
    }

    @Test fun releasedItemIsSentAgainWithNoAttemptCounted() {
        val q = LiveQueue(maxInFlight = 1)
        q.add(item(1))
        val sent = q.next()!!
        q.release(sent.seq)
        assertEquals(0, q.next()?.attempts)
    }
}
