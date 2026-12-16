package com.witnessrecord.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedStreamsTest {
    private val day = SavedStream.DAY_MS
    private val now = 1_800_000_000_000L
    private fun link(id: String) = "https://live.example/live/$id#key$id"
    private fun stream(id: String, startedAt: Long = now, endedAt: Long? = null) = SavedStream(id, link(id), startedAt, endedAt)

    @Test fun idIsTheSegmentBetweenLiveAndTheKeyFragment() {
        assertEquals("abc123", SavedStreamList.idOf("https://relay.example/live/abc123#KEYKEY"))
        assertEquals("abc123", SavedStreamList.idOf("http://127.0.0.1:8787/live/abc123"))
    }

    @Test fun savedStreamsKeepForThirtyDaysThenDrop() {
        val s = stream("a", startedAt = now)
        assertFalse(s.isExpired(now + 30 * day - 1))
        assertTrue(s.isExpired(now + 30 * day + 1))
        val raw = SavedStreamList.encode(listOf(s, stream("b", startedAt = now - 31 * day)))
        assertEquals(listOf("a"), SavedStreamList.decode(raw, now).map { it.id })
    }

    @Test fun daysLeftRoundsUpAndNeverGoesNegative() {
        val s = stream("a", startedAt = now)
        assertEquals(30, s.daysLeft(now))
        assertEquals(30, s.daysLeft(now + 1))
        assertEquals(1, s.daysLeft(now + 30 * day - 1))
        assertEquals(0, s.daysLeft(now + 31 * day))
    }

    @Test fun newestGoesFirstAndTheSameStreamIsNotListedTwice() {
        val list = SavedStreamList.added(listOf(stream("a")), stream("b"), now)
        assertEquals(listOf("b", "a"), list.map { it.id })
        val again = SavedStreamList.added(list, stream("a"), now)
        assertEquals(listOf("a", "b"), again.map { it.id })
    }

    @Test fun endingAndRemovingMatchByLink() {
        val list = listOf(stream("a"), stream("b"))
        val ended = SavedStreamList.ended(list, link("b"), now + 5)
        assertNull(ended.first { it.id == "a" }.endedAt)
        assertEquals(now + 5, ended.first { it.id == "b" }.endedAt)
        assertEquals(listOf("a"), SavedStreamList.removed(list, link("b")).map { it.id })
    }

    @Test fun aDamagedListReadsAsEmptyRatherThanCrashing() {
        assertTrue(SavedStreamList.decode("not json", now).isEmpty())
        assertTrue(SavedStreamList.decode(null, now).isEmpty())
        assertTrue(SavedStreamList.decode("", now).isEmpty())
    }

    @Test fun theListSurvivesAnEncodeDecodeRoundTrip() {
        val list = listOf(stream("a", endedAt = now + 9), stream("b"))
        assertEquals(list, SavedStreamList.decode(SavedStreamList.encode(list), now))
    }
}
