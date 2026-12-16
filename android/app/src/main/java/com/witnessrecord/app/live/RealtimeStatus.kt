package com.witnessrecord.app.live

import com.witnessrecord.app.service.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the screens show about the current Realtime stream. Written by
 * [LiveUploader] through [listener] (from its worker thread; the flows are
 * thread-safe), read by the recording screen, Home and Settings. The iOS
 * build's `RealtimeStatus`.
 */
object RealtimeStatus {
    /** The free-minutes nudge to show on Home once a recording is over. */
    enum class Prompt(val wire: String) { HALFWAY("halfway"), USED("used") }

    private val liveFlow = MutableStateFlow(false)
    private val viewerFlow = MutableStateFlow<String?>(null)
    private val healthFlow = MutableStateFlow(LiveQueue.Health.GOOD)
    private val quotaFlow = MutableStateFlow(false)
    private val contactsFlow = MutableStateFlow(0)
    private val freeFlow by lazy { MutableStateFlow(RealtimeSettings.FreeMinutes.remainingSeconds) }
    private val promptFlow = MutableStateFlow<Prompt?>(null)

    val isLive: StateFlow<Boolean> = liveFlow.asStateFlow()
    val viewerUrl: StateFlow<String?> = viewerFlow.asStateFlow()
    val health: StateFlow<LiveQueue.Health> = healthFlow.asStateFlow()

    /** A free user's minutes ran out mid-recording: Realtime stopped, recording and cloud upload carried on. */
    val stoppedForQuota: StateFlow<Boolean> = quotaFlow.asStateFlow()

    /** Contacts the relay emailed the watch link to for the current stream. */
    val contactsEmailed: StateFlow<Int> = contactsFlow.asStateFlow()
    val freeSecondsRemaining: StateFlow<Double> get() = freeFlow
    val prompt: StateFlow<Prompt?> = promptFlow.asStateFlow()

    fun dismissPrompt() { promptFlow.value = null }
    fun refreshFreeMinutes() { freeFlow.value = RealtimeSettings.FreeMinutes.remainingSeconds }

    /**
     * A listener for one stream, handed to [LiveStream.startForCurrentRecording].
     * One per stream, because a stream's last segments can still be draining
     * when the next recording starts: the old stream finishing must not touch
     * what the screens show about the new one.
     */
    fun newListener(): LiveUploader.Listener = object : LiveUploader.Listener {
        private var link: String? = null
        private val current: Boolean get() = link != null && viewerFlow.value == link

        override fun onStarted(viewerUrl: String) {
            link = viewerUrl
            SavedStreams.add(viewerUrl)
            viewerFlow.value = viewerUrl
            healthFlow.value = LiveQueue.Health.GOOD
            quotaFlow.value = false
            contactsFlow.value = 0
            liveFlow.value = true
            refreshFreeMinutes()
        }

        override fun onHealth(health: LiveQueue.Health) { if (current) healthFlow.value = health }

        override fun onContactsNotified(count: Int) { if (current) contactsFlow.value = count }

        override fun onQuotaExhausted() {
            refreshFreeMinutes()
            if (!current) return
            // No longer streaming, so no longer claiming to be live.
            liveFlow.value = false
            quotaFlow.value = true
        }

        override fun onEnded(stoppedForQuota: Boolean) {
            link?.let { SavedStreams.markEnded(it) }
            refreshFreeMinutes()
            if (current) {
                liveFlow.value = false
                if (stoppedForQuota) quotaFlow.value = true
            }
            decidePrompt()
        }

        override fun onAbandoned() {
            link?.let { SavedStreams.remove(it) }
            if (current) {
                viewerFlow.value = null
                liveFlow.value = false
            }
        }
    }

    private fun decidePrompt() {
        if (RealtimeSettings.isEntitled) return
        val month = RealtimeSettings.FreeMinutes.month()
        val shown = Prompt.entries.filter { Prefs.getString(promptKey(it)) == month }.toSet()
        val decision = FreeMinutePrompts.decide(RealtimeSettings.FreeMinutes.usedSeconds, shown)
        decision.mark.forEach { Prefs.setString(promptKey(it), month) }
        decision.show?.let { promptFlow.value = it }
    }

    private fun promptKey(prompt: Prompt) = "realtime.prompt.${prompt.wire}"
}

/**
 * When to nudge about the free minutes: after the recording that crosses 5 of
 * the 10, and again after the one that uses the last of them, each at most
 * once a month. Kept apart from the screens so the rule can be tested.
 */
object FreeMinutePrompts {
    const val HALFWAY_SECONDS = 5.0 * 60

    /** [show] is the prompt to open, if any; [mark] are the prompts to record as shown this month. */
    data class Decision(val show: RealtimeStatus.Prompt?, val mark: Set<RealtimeStatus.Prompt>)

    fun decide(usedSeconds: Double, shownThisMonth: Set<RealtimeStatus.Prompt>): Decision {
        val none = Decision(null, emptySet())
        return when {
            usedSeconds >= RealtimeSettings.FreeMinutes.MONTHLY_ALLOWANCE_SECONDS ->
                if (RealtimeStatus.Prompt.USED in shownThisMonth) none
                else Decision(RealtimeStatus.Prompt.USED, setOf(RealtimeStatus.Prompt.USED, RealtimeStatus.Prompt.HALFWAY))
            usedSeconds >= HALFWAY_SECONDS ->
                if (RealtimeStatus.Prompt.HALFWAY in shownThisMonth) none
                else Decision(RealtimeStatus.Prompt.HALFWAY, setOf(RealtimeStatus.Prompt.HALFWAY))
            else -> none
        }
    }
}
