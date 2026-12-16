package com.witnessrecord.app.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.witnessrecord.app.MainActivity
import com.witnessrecord.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives instant alerts: "someone is streaming to you", and the test alert
 * sent right after pairing. The iOS build's notification service extension.
 *
 * The message is data only - the sealed box ("w") plus "s" (stream id) or
 * "t":"test". The box opens only with this phone's key; the notification is
 * built here, with the sender's name and a tap that opens the stream in the
 * app. A box that doesn't open still shows the generic alert, so a contact is
 * never left unaware that someone is live.
 */
class LiveAlertService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        scope.launch { PushRegistry.tokenChanged(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        val box = data["w"] ?: return
        val isTest = data["t"] == "test"
        val opened = PushBox.handle?.let { PushBox.open(box, it) }
        show(this, opened, isTest, data["s"])
    }

    companion object {
        const val CHANNEL_ID = "live_alerts"

        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID, context.getString(R.string.push_channel_name), NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.push_channel_desc)
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }

        internal fun show(context: Context, opened: PushBox.Message?, isTest: Boolean, streamId: String?) {
            ensureChannel(context)
            val name = opened?.n?.trim()?.takeIf { it.isNotEmpty() }
            val title = when {
                isTest -> name ?: context.getString(R.string.push_test_title_generic)
                else -> name ?: context.getString(R.string.push_live_title_generic)
            }
            val body = context.getString(if (isTest) R.string.push_test_body else R.string.push_live_body)

            // The watch link, if the box opened and it's one: tapping opens it
            // in the app (validated again there). Otherwise just the app.
            val link = if (isTest) null else opened?.l?.takeIf { WatchLink.parse(it) != null }
            val tap = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (link != null) { action = Intent.ACTION_VIEW; data = Uri.parse(link) }
            }
            val id = (streamId ?: "test").hashCode()
            val pending = PendingIntent.getActivity(
                context, id, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_record)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(if (isTest) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(id, notification) }
        }
    }
}
