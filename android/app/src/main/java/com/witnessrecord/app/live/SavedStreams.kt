package com.witnessrecord.app.live

import com.witnessrecord.app.service.SecureStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One saved Realtime stream. The decryption key lives only in the watch link,
 * and the link lives only on this phone (and with whoever it was sent to), so
 * this list is how the person gets back to a stream during its 30 days.
 * The iOS build's `SavedStream`.
 */
@Serializable
data class SavedStream(
    val id: String,
    val link: String,
    val startedAt: Long,
    val endedAt: Long? = null,
) {
    val expiresAt: Long get() = startedAt + RETENTION_MS
    fun isExpired(now: Long = System.currentTimeMillis()) = expiresAt < now

    /** Whole days left, rounded up, never below zero. */
    fun daysLeft(now: Long = System.currentTimeMillis()): Int =
        ((expiresAt - now).coerceAtLeast(0) + DAY_MS - 1).div(DAY_MS).toInt()

    companion object {
        const val DAY_MS = 24L * 3600 * 1000
        const val RETENTION_MS = 30 * DAY_MS
    }
}

/** The list's storage format and rules, apart from where it is kept, so they can be tested. */
object SavedStreamList {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(raw: String?, now: Long): List<SavedStream> {
        if (raw.isNullOrBlank()) return emptyList()
        val all = runCatching { json.decodeFromString<List<SavedStream>>(raw) }.getOrDefault(emptyList())
        return all.filter { !it.isExpired(now) }
    }

    fun encode(list: List<SavedStream>): String = json.encodeToString(list)

    /** The stream id a watch link points at: `.../live/<id>#<key>`. */
    fun idOf(link: String): String = link.substringAfter("/live/", link).substringBefore('#')

    fun added(list: List<SavedStream>, stream: SavedStream, now: Long): List<SavedStream> =
        (listOf(stream) + list.filterNot { it.id == stream.id }).filter { !it.isExpired(now) }

    fun ended(list: List<SavedStream>, link: String, at: Long): List<SavedStream> =
        list.map { if (it.link == link) it.copy(endedAt = at) else it }

    fun removed(list: List<SavedStream>, link: String): List<SavedStream> = list.filterNot { it.link == link }
}

/**
 * Saved streams, newest first, kept encrypted in [SecureStore]: a link is the
 * key to its video, so it is not left in the plain preferences file.
 */
object SavedStreams {
    private val state: MutableStateFlow<List<SavedStream>> by lazy {
        MutableStateFlow(SavedStreamList.decode(SecureStore.string(SecureStore.Key.LIVE_STREAMS), System.currentTimeMillis()))
    }
    val all: StateFlow<List<SavedStream>> get() = state

    @Synchronized fun add(link: String, now: Long = System.currentTimeMillis()) =
        update(SavedStreamList.added(state.value, SavedStream(SavedStreamList.idOf(link), link, now), now))

    @Synchronized fun markEnded(link: String, now: Long = System.currentTimeMillis()) =
        update(SavedStreamList.ended(state.value, link, now))

    @Synchronized fun remove(link: String) = update(SavedStreamList.removed(state.value, link))

    private fun update(list: List<SavedStream>) {
        state.value = list
        SecureStore.set(SavedStreamList.encode(list), SecureStore.Key.LIVE_STREAMS)
    }
}
