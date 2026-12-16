package com.witnessrecord.app.live

import com.witnessrecord.app.BuildConfig
import com.witnessrecord.app.model.EmergencyContact
import com.witnessrecord.app.service.Prefs
import com.witnessrecord.app.service.SecureStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneOffset

/**
 * Witness Realtime: how a recording is sent, who may stream, and the free
 * monthly minutes. The iOS build's `RealtimeSettings`
 * (spec: Witness_Realtime_Spec.md section 8 and 16).
 *
 * Nothing here is reachable from the app's screens yet. [isAvailable] is false
 * until a relay address is built in, so all of Realtime stays out of sight.
 */
object RealtimeSettings {
    enum class UploadMode(val wire: String) {
        /** Today's behaviour: chunks to Drive, Dropbox or WebDAV only. */
        CLOUD_ONLY("cloudOnly"),

        /** Live stream to the relay, plus the full-quality copy in the cloud. */
        REALTIME_AND_CLOUD("realtimeAndCloud"),

        /** Live stream only; the footage also stays in the app's library. */
        REALTIME_ONLY("realtimeOnly");

        val streams: Boolean get() = this != CLOUD_ONLY

        companion object {
            fun fromWire(value: String?) = entries.firstOrNull { it.wire == value }
        }
    }

    private const val UPLOAD_MODE_KEY = "realtime.uploadMode"
    private const val AUTO_SEND_KEY = "realtime.autoSendLinkToContacts"
    private const val ENTITLED_KEY = "realtimeEntitled"
    private const val DEV_RELAY_KEY = "realtime.dev.relayUrl"

    /**
     * Whether a Realtime plan is active: Play Billing says this account owns the
     * Realtime subscription (`ProEntitlement` writes it). The relay checks the
     * purchase with Google again for every session, so this only decides what the
     * app offers; the relay decides what it allows.
     */
    val isEntitled: Boolean get() = Prefs.getBool(ENTITLED_KEY, false)

    /** Called by `ProEntitlement` when Play's purchase records change. */
    fun setEntitled(value: Boolean) {
        if (isEntitled == value) return
        Prefs.setBool(ENTITLED_KEY, value)
        // A subscriber with no saved choice moves to Realtime + cloud, and back to cloud only if it lapses.
        modeFlowBacking.value = uploadMode
        LiveSession.reset()
    }

    /** The Realtime purchase tokens the relay verifies with Google (empty for anyone not subscribed). */
    fun purchaseTokens(): List<String> =
        SecureStore.string(SecureStore.Key.REALTIME_PURCHASES)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    fun setPurchaseTokens(tokens: List<String>) {
        if (tokens.isEmpty()) SecureStore.delete(SecureStore.Key.REALTIME_PURCHASES)
        else SecureStore.set(tokens.joinToString("\n"), SecureStore.Key.REALTIME_PURCHASES)
        LiveSession.reset()
    }

    /** The chosen mode; subscribers default to Realtime + cloud, everyone else to cloud only. */
    var uploadMode: UploadMode
        get() = UploadMode.fromWire(Prefs.getString(UPLOAD_MODE_KEY))
            ?: if (isEntitled) UploadMode.REALTIME_AND_CLOUD else UploadMode.CLOUD_ONLY
        set(value) {
            Prefs.setString(UPLOAD_MODE_KEY, value.wire)
            modeFlowBacking.value = value
        }

    private val modeFlowBacking by lazy { MutableStateFlow(uploadMode) }

    /** The same setting as a flow, so the Home switch and the Settings picker stay one setting. */
    val uploadModeFlow: StateFlow<UploadMode> get() = modeFlowBacking

    /** Who the relay emails the watch link to: contacts with an email address. */
    fun contactsForLink(context: android.content.Context): List<String> =
        EmergencyContact.load(context).filter { it.canReceiveFootage }.mapNotNull { it.email }

    /** Emergency contacts get the watch link when Realtime starts. On by default (decided 2026-11-26). */
    var autoSendLinkToContacts: Boolean
        get() = Prefs.getBool(AUTO_SEND_KEY, true)
        set(value) = Prefs.setBool(AUTO_SEND_KEY, value)

    /**
     * The relay this build talks to, or null when Realtime isn't available at
     * all. A debug build can be pointed at a dev relay by writing its address to
     * the `realtime.dev.relayUrl` preference.
     */
    val relayBaseUrl: String?
        get() {
            if (BuildConfig.DEBUG) {
                Prefs.getString(DEV_RELAY_KEY)?.trim()?.takeIf { it.startsWith("http") }?.let { return it.trimEnd('/') }
            }
            return BuildConfig.REALTIME_RELAY_URL.trim().takeIf { it.startsWith("http") }?.trimEnd('/')
        }

    val isAvailable: Boolean get() = relayBaseUrl != null

    // ------------------------------------------------------------ per recording

    /** Set from the record screen's LIVE switch for the next recording only; null means "use the mode setting". */
    @Volatile var nextRecordingOverride: Boolean? = null

    @Volatile var activeRecordingStreams = false
        private set
    @Volatile private var activeRecordingSkipsCloud = false

    /**
     * Whether a recording starting now should stream, fixed once so a settings
     * change mid-recording can't split one recording two ways. An emergency
     * start (quick tile, widget, assistant) streams even for someone on the
     * free minutes, so a real emergency is always covered.
     */
    fun beginRecording(emergency: Boolean, cloudAccountConnected: Boolean) {
        val mode = uploadMode
        var wants = nextRecordingOverride ?: mode.streams
        nextRecordingOverride = null
        if (emergency) wants = true
        val allowed = isAvailable && (isEntitled || FreeMinutes.remainingSeconds > 0)
        activeRecordingStreams = wants && allowed
        // Realtime only skips the cloud while it really is streaming; if
        // Realtime couldn't start, the cloud upload is the fallback. An
        // emergency start keeps the cloud copy whenever an account is connected.
        activeRecordingSkipsCloud = activeRecordingStreams && mode == UploadMode.REALTIME_ONLY &&
            !(emergency && cloudAccountConnected)
    }

    /** Read per chunk by the upload pipeline, so switching back to the cloud takes effect at once. */
    val recordingSkipsCloud: Boolean
        get() = activeRecordingSkipsCloud && uploadMode == UploadMode.REALTIME_ONLY

    // ----------------------------------------------------------- protected mode

    /**
     * Protected streams can't be deleted by anyone for 24 hours. On by default;
     * can be turned off only until the first protected recording, then locked
     * on (the relay enforces the same lock per account).
     */
    object ProtectedMode {
        private const val KEY = "realtime.protectedMode"
        private const val LOCKED_KEY = "realtime.protectedLocked"
        val isLocked: Boolean get() = Prefs.getBool(LOCKED_KEY, false)
        val isOn: Boolean get() = isLocked || Prefs.getBool(KEY, true)
        fun setOn(value: Boolean) { if (!isLocked) Prefs.setBool(KEY, value) }
        fun lock() = Prefs.setBool(LOCKED_KEY, true)
    }

    // -------------------------------------------------------------- free minutes

    /**
     * Every user gets 10 Realtime minutes a month, counted on the phone so the
     * meter works offline and at once. The relay counts per account too, and
     * its figure wins whenever it reports one ([sync]).
     */
    object FreeMinutes : LiveUploader.Meter {
        const val MONTHLY_ALLOWANCE_SECONDS = 10.0 * 60
        private const val USED_KEY = "realtime.free.usedSeconds"
        private const val MONTH_KEY = "realtime.free.month"

        /** The calendar month in UTC, "2026-12", which is when the allowance resets. */
        fun month(nowMillis: Long = System.currentTimeMillis()): String {
            val d = Instant.ofEpochMilli(nowMillis).atZone(ZoneOffset.UTC)
            return "%04d-%02d".format(d.year, d.monthValue)
        }

        val usedSeconds: Double
            get() = if (Prefs.getString(MONTH_KEY) != month()) 0.0 else Prefs.shared.getFloat(USED_KEY, 0f).toDouble()

        override val remainingSeconds: Double get() = remaining(usedSeconds)

        fun remaining(used: Double): Double = (MONTHLY_ALLOWANCE_SECONDS - used).coerceAtLeast(0.0)

        override fun sync(remaining: Double) {
            Prefs.setString(MONTH_KEY, month())
            Prefs.shared.edit().putFloat(USED_KEY, (MONTHLY_ALLOWANCE_SECONDS - remaining).coerceAtLeast(0.0).toFloat()).apply()
        }

        override fun consume(seconds: Double) {
            if (seconds <= 0 || isEntitled) return
            Prefs.setString(MONTH_KEY, month())
            Prefs.shared.edit().putFloat(USED_KEY, (usedSeconds + seconds).toFloat()).apply()
        }
    }
}
