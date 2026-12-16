package com.witnessrecord.app.live

import com.google.android.gms.tasks.Tasks
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.witnessrecord.app.BuildConfig
import com.witnessrecord.app.WitnessApplication
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Google Play Integrity for the free Realtime minutes: the Android counterpart
 * of the iOS build's DeviceCheck token.
 *
 * With no Play purchase, the relay gives 10 free minutes a month. The token
 * proves to the relay (through Google) that the request comes from the app
 * Google Play distributes, on a genuine certified phone, so a script, an
 * emulator or a repackaged copy can't claim free minutes. It is bound to the
 * session request by [requestHash].
 *
 * Standard API: the provider is prepared once and kept, each request is a fast
 * call. Everything here blocks; call it off the main thread (the session
 * request already runs on its own thread).
 */
object PlayIntegrity : LiveSession.Attester {
    /**
     * The hash the token is bound to: hex SHA-256 of "WS1|integrity|<time>|<deviceKey>",
     * the same time and key the session request carries. The relay recomputes it.
     */
    fun requestHash(time: String, deviceKey: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("WS1|integrity|$time|$deviceKey".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Volatile private var provider: StandardIntegrityManager.StandardIntegrityTokenProvider? = null

    /** Null when the build has no cloud project, Play Services can't help, or Google refuses: the relay then lets the minutes through. */
    override fun token(requestHash: String): String? {
        if (BuildConfig.PLAY_CLOUD_PROJECT_NUMBER == 0L) return null
        return runCatching {
            val manager = IntegrityManagerFactory.createStandard(WitnessApplication.appContext)
            val ready = provider ?: Tasks.await(
                manager.prepareIntegrityToken(
                    StandardIntegrityManager.PrepareIntegrityTokenRequest.builder()
                        .setCloudProjectNumber(BuildConfig.PLAY_CLOUD_PROJECT_NUMBER).build(),
                ),
                60, TimeUnit.SECONDS,
            ).also { provider = it }
            Tasks.await(
                ready.request(StandardIntegrityManager.StandardIntegrityTokenRequest.builder().setRequestHash(requestHash).build()),
                30, TimeUnit.SECONDS,
            ).token()
        }.onFailure {
            // A stale provider (the Play app updated, the cache expired) is rebuilt next time.
            provider = null
            com.witnessrecord.app.service.EventLogger.log("realtime.integrity_failed", detail = it.javaClass.simpleName)
        }.getOrNull()
    }
}
