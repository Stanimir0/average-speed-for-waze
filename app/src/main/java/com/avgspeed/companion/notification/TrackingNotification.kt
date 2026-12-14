package com.avgspeed.companion.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.avgspeed.companion.R
import com.avgspeed.companion.domain.VisibilityOverride
import com.avgspeed.companion.domain.VisibilityPolicy
import com.avgspeed.companion.integration.Platform
import com.avgspeed.companion.tracking.TrackingService
import com.avgspeed.companion.tracking.TrackingUiState
import com.avgspeed.companion.ui.Formats
import com.avgspeed.companion.ui.MainActivity
import com.avgspeed.companion.ui.ResetConfirmActivity

object TrackingNotification {
    const val CHANNEL_ID = "tracking"
    const val ID = 1
    const val STOPPED_ID = 2

    fun createChannel(context: Context) {
        val c = ContextCompat.getContextForLanguage(context)
        val channel = NotificationChannel(
            CHANNEL_ID, c.getString(R.string.channel_tracking), NotificationManager.IMPORTANCE_LOW,
        )
        channel.setShowBadge(false)
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** The visible text; the caller re-posts only when this changes. */
    fun text(context: Context, state: TrackingUiState): String {
        val c = ContextCompat.getContextForLanguage(context)
        val text = c.getString(R.string.notification_text, Formats.average(c, state), Formats.status(c, state))
        val blind = state.settings.autoShow && !Platform.hasUsageAccess(context)
        return if (blind) c.getString(R.string.notification_no_usage) + " · " + text else text
    }

    /** Where Waze is followed, "Show" only means something after a "Hide". */
    fun offersShow(context: Context, state: TrackingUiState) =
        state.override == VisibilityOverride.MANUAL_HIDDEN ||
            !VisibilityPolicy.followsWaze(state.settings.autoShow, Platform.hasUsageAccess(context))

    /** Posted when Android has killed the tracking process. */
    fun stopped(context: Context): Notification {
        val c = ContextCompat.getContextForLanguage(context)
        val open = PendingIntent.getActivity(
            context, 5,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_speed)
            .setContentTitle(c.getString(R.string.stopped_title))
            .setContentText(c.getString(R.string.stopped_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(c.getString(R.string.stopped_text)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    }

    fun build(context: Context, state: TrackingUiState, overlayShown: Boolean): Notification {
        val c = ContextCompat.getContextForLanguage(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS,
        )
        val toggle = when {
            overlayShown -> action(context, c.getString(R.string.action_hide), TrackingService.ACTION_HIDE, 1)
            offersShow(context, state) ->
                action(context, c.getString(R.string.action_show), TrackingService.ACTION_SHOW, 2)
            else -> null
        }
        val reset = PendingIntent.getActivity(context, 3, ResetConfirmActivity.intent(context), FLAGS)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
        toggle?.let(builder::addAction)
        return builder
            .setSmallIcon(R.drawable.ic_speed)
            .setContentTitle(c.getString(R.string.notification_title))
            .setContentText(text(context, state))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, c.getString(R.string.action_reset), reset)
            .addAction(action(context, c.getString(R.string.action_stop), TrackingService.ACTION_STOP, 4))
            .build()
    }

    private fun action(c: Context, label: String, serviceAction: String, requestCode: Int): NotificationCompat.Action {
        val intent = Intent(c, TrackingService::class.java).setAction(serviceAction)
        val pending = PendingIntent.getService(c, requestCode, intent, FLAGS)
        return NotificationCompat.Action(0, label, pending)
    }

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
}
