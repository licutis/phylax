package com.asksakis.freegate.push

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.preference.PreferenceManager
import com.asksakis.freegate.notifications.AlarmSoundPlayer
import com.asksakis.freegate.notifications.AlertFilter
import com.asksakis.freegate.notifications.CameraMuteStore
import com.asksakis.freegate.notifications.DetectionSoundPlayer
import com.asksakis.freegate.notifications.FrigateAlertService
import com.asksakis.freegate.notifications.FrigateNotifier
import com.asksakis.freegate.widget.HomeWidgets
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives alert pushes from the phylax-fcm-server relay and posts them through the same
 * [FrigateNotifier] the WebSocket service uses. Filtering, cooldowns and per-review dedupe
 * are the relay's job, driven by this phone's settings (see [DevicePrefs]).
 */
class FrigateFcmService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        // Turning notifications off unregisters (PushBridge.sync); this drops stragglers.
        if (!prefs.getBoolean("notifications_enabled", false)) return

        val alert = FcmReview.toAlert(message.data)
        if (alert == null) {
            Log.w(TAG, "Ignoring push v=${message.data["v"]} kind=${message.data["kind"]}")
            return
        }
        // The relay already skips muted cameras (mutes travel in DevicePrefs). This only
        // catches a mute set in the seconds before that sync reached the relay.
        val muteStore = CameraMuteStore.getInstance(this)
        if (muteStore.isCameraMuted(alert.camera, muteStore.loadGroupCameras())) {
            Log.d(TAG, "Skipped (mute) camera=${alert.camera}")
            return
        }

        val also = FcmReview.alsoSeenOn(message.data)
        if (also.isNotEmpty()) {
            updateMerged(alert, also)
            return
        }

        Log.d(TAG, "Notifying id=${alert.id} camera=${alert.camera} severity=${alert.severity}")
        prefs.edit().putLong(FrigateAlertService.PREF_LAST_ALERT_MS, System.currentTimeMillis()).apply()
        if (NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            when (alert.severity) {
                AlertFilter.Severity.ALERT -> AlarmSoundPlayer.play(this)
                AlertFilter.Severity.DETECTION -> DetectionSoundPlayer.play(this)
            }
        }
        val notifier = FrigateNotifier(this)
        notifier.notify(alert, tapAction(this))
        val payload = message.data[FcmReview.KEY_PAYLOAD]
        if (alert.thumbnailPath != null && payload != null) {
            SnapshotRepostWorker.enqueue(this, payload)
        } else {
            HomeWidgets.onAlert(this, alert, notifier.describeSubject(alert), null)
        }
    }

    /**
     * V1 registration: fires after PushBridge's register(), on FID changes and on routine
     * startup syncs. The worker it enqueues must never call register() itself (see
     * PushRegisterWorker), or the two feed each other.
     */
    override fun onRegistered(installationId: String) {
        Log.d(TAG, "onRegistered FID …${installationId.takeLast(6)}")
        // Only report while notifications are on; otherwise the relay would push to a
        // phone that posts nothing (see PushBridge.sync).
        if (PreferenceManager.getDefaultSharedPreferences(this).getBoolean("notifications_enabled", false)) {
            PushRegisterWorker.enqueue(this)
        }
    }

    /**
     * Overlap-group merge (plan D12): the relay re-sends the ORIGINAL review plus the cameras
     * that also saw it. Update that notification in place (same id, setOnlyAlertOnce, so
     * it stays silent) and keep the snapshot already shown instead of fetching it again. A
     * notification the user already dismissed is not brought back.
     */
    private fun updateMerged(alert: AlertFilter.Alert, also: List<String>) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        val active = nm.activeNotifications.firstOrNull { it.id == alert.id.hashCode() }
        if (active == null) {
            Log.d(TAG, "Merge for ${alert.id}: notification already dismissed, not re-posting")
            return
        }
        val extras = active.notification.extras
        @Suppress("DEPRECATION")
        val picture = extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_PICTURE)
            ?: (extras.getParcelable<android.graphics.drawable.Icon>(android.app.Notification.EXTRA_PICTURE_ICON)
                ?.loadDrawable(this) as? android.graphics.drawable.BitmapDrawable)?.bitmap
        Log.d(TAG, "Merge into ${alert.id}: also seen on $also")
        FrigateNotifier(this).notify(alert, tapAction(this), snapshot = picture, alsoSeenOn = also)
    }

    companion object {
        private const val TAG = "FrigateFcm"

        /** Same preference and default as the WebSocket service's tap action. */
        fun tapAction(context: Context): FrigateNotifier.TapAction =
            if (PreferenceManager.getDefaultSharedPreferences(context).getString("notify_tap_action", "review") == "home")
                FrigateNotifier.TapAction.HOME
            else FrigateNotifier.TapAction.REVIEW
    }
}
