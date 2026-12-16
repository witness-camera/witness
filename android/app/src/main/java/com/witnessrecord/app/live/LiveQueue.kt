package com.witnessrecord.app.live

/**
 * Which segment goes to the relay next. The rules of the iOS build's
 * `LiveUploader`, kept apart from the network so they can be tested
 * (spec section 9): live first, backlog second.
 *
 *  - The init segment always goes first, and holds back every media segment
 *    until it is through, since a viewer can't play anything without it.
 *  - Then the newest segment, so viewers stay live.
 *  - Then the backlog, oldest first, so any gap fills in behind.
 *
 * Not thread safe: the uploader drives it from one thread.
 */
class LiveQueue(val maxInFlight: Int = 2) {
    class Item(
        val seq: Int,
        val isInit: Boolean,
        val codecs: String?,
        val duration: Double?,
        val sha256: String,
        val prevHash: String,
        val deviceTime: String,
        val signature: String?,
        val attempts: Int = 0,
    ) {
        fun retried() = Item(seq, isInit, codecs, duration, sha256, prevHash, deviceTime, signature, attempts + 1)
    }

    enum class Health { GOOD, SLOW, BACKLOG }

    private val pending = linkedMapOf<Int, Item>()
    private val inFlight = mutableSetOf<Int>()
    private var newestSeq = -1

    val isEmpty: Boolean get() = pending.isEmpty() && inFlight.isEmpty()
    val hasRoom: Boolean get() = inFlight.size < maxInFlight

    fun add(item: Item) {
        pending[item.seq] = item
        if (!item.isInit) newestSeq = maxOf(newestSeq, item.seq)
    }

    /** The next item to start sending, or null if nothing should go now. Marks it in flight. */
    fun next(): Item? {
        if (!hasRoom) return null
        val ready = pending.values.filter { it.seq !in inFlight }
        val item = ready.filter { it.isInit }.minByOrNull { it.seq }
            // An unsent init means media can't play yet; hold media behind it.
            ?: if (pending.values.any { it.isInit }) null
            else ready.firstOrNull { it.seq == newestSeq } ?: ready.minByOrNull { it.seq }
        if (item != null) inFlight += item.seq
        return item
    }

    /** It arrived. */
    fun delivered(seq: Int) {
        inFlight -= seq
        pending.remove(seq)
    }

    /** It failed in a way worth another go; it goes back to waiting. */
    fun failed(item: Item): Item {
        inFlight -= item.seq
        val again = item.retried()
        pending[item.seq] = again
        return again
    }

    /** The relay will never take it (or the allowance ran out): drop it so the stream keeps moving. */
    fun dropped(seq: Int) {
        inFlight -= seq
        pending.remove(seq)
    }

    /** Throw away every media segment still waiting, keeping any init: the allowance is used up. */
    fun dropMedia() {
        pending.entries.removeAll { !it.value.isInit && it.key !in inFlight }
    }

    /** Back to waiting, with no mark against it: the session expired, nothing was wrong with the segment. */
    fun release(seq: Int) {
        inFlight -= seq
    }

    /** Green: nothing waiting. Amber: one or two segments behind. Red: a backlog building. */
    fun health(): Health {
        val waiting = pending.values.count { !it.isInit }
        return when {
            waiting <= 1 -> Health.GOOD
            waiting <= 4 -> Health.SLOW
            else -> Health.BACKLOG
        }
    }

    /** Seconds to wait before trying a failed item again: 1, 2, 4, then 8. */
    fun backoffSeconds(item: Item): Double = minOf(8.0, 0.5 * Math.pow(2.0, minOf(item.attempts, 4).toDouble()))
}
