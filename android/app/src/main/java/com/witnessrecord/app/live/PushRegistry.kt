package com.witnessrecord.app.live

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.witnessrecord.app.BuildConfig
import com.witnessrecord.app.service.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Registers this phone with the relay for "someone is streaming to you"
 * alerts. The iOS build's `PushRegistry`, over Firebase Cloud Messaging.
 *
 * Asked for only when someone uses the contact exchange (showing or scanning a
 * code): that's when they become somebody's emergency contact. After that the
 * token is refreshed on every launch and whenever Firebase replaces it.
 *
 * Built without Firebase settings (see local.properties.example) this does
 * nothing, and contact cards go out without push details: the person still
 * gets the email.
 */
object PushRegistry {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    val isConfigured: Boolean
        get() = BuildConfig.FCM_APP_ID.isNotBlank() && BuildConfig.FCM_API_KEY.isNotBlank() &&
            BuildConfig.FCM_PROJECT_ID.isNotBlank() && BuildConfig.FCM_SENDER_ID.isNotBlank()

    /** Whether this phone has a handle to share on its contact card. */
    val isRegistered: Boolean get() = PushBox.handle != null

    /** Sets Firebase up from the build's settings. Call once from Application.onCreate. */
    fun initialize(context: Context) {
        if (!isConfigured || FirebaseApp.getApps(context).isNotEmpty()) return
        val options = FirebaseOptions.Builder()
            .setApplicationId(BuildConfig.FCM_APP_ID)
            .setApiKey(BuildConfig.FCM_API_KEY)
            .setProjectId(BuildConfig.FCM_PROJECT_ID)
            .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
            .build()
        runCatching { FirebaseApp.initializeApp(context, options) }
    }

    /**
     * Registers with the relay. Returns once registered, or after a few seconds
     * if Firebase or the relay doesn't answer. Notification permission is asked
     * for by the caller (onboarding, or the screen that needs it).
     */
    suspend fun ensureRegistered(context: Context) {
        if (!isConfigured || RealtimeSettings.relayBaseUrl == null) return
        initialize(context)
        val token = withTimeoutOrNull(8000) {
            runCatching { FirebaseMessaging.getInstance().token.await() }.getOrNull()
        } ?: return
        upload(token)
    }

    /** On launch: if already registered, refresh the token silently. */
    suspend fun refreshIfRegistered(context: Context) {
        if (isRegistered) ensureRegistered(context)
    }

    /** Firebase replaced the token (from the messaging service). */
    suspend fun tokenChanged(token: String) {
        if (isRegistered) upload(token)
    }

    private suspend fun upload(token: String) = withContext(Dispatchers.IO) {
        val base = RealtimeSettings.relayBaseUrl ?: return@withContext
        PushBox.publicKey   // make sure the key exists before the handle is shared
        val body = buildJsonObject {
            put("token", token)
            put("platform", "fcm")
            put("env", "production")
            val h = PushBox.handle
            val s = SecureStore.string(SecureStore.Key.PUSH_SECRET)
            if (h != null && s != null) { put("handle", h); put("secret", s) }
        }.toString()
        val req = Request.Builder().url("$base/v1/push/register")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@use
                val obj = Json.parseToJsonElement(resp.body?.string() ?: return@use).jsonObject
                val h = obj["handle"]?.jsonPrimitive?.content ?: return@use
                val s = obj["secret"]?.jsonPrimitive?.content ?: return@use
                SecureStore.set(s, SecureStore.Key.PUSH_SECRET)
                PushBox.handle = h
            }
        }
    }
}
