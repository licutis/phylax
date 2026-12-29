package com.asksakis.freegate.push

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.google.firebase.messaging.FirebaseMessaging

/**
 * Fork build: alerts arrive by FCM from the phylax-fcm-server relay (https://github.com/licutis/phylax-fcm-server), so the WebSocket alert
 * service never runs. Called from [com.asksakis.freegate.notifications.FrigateAlertService.updateForContext]
 * on every app launch and notification-setting change, which makes it the heartbeat too.
 */
object PushBridge {
    const val HANDLES_ALERTS = true

    // Held strongly: SharedPreferences keeps only weak references to its listeners.
    private var settingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun sync(context: Context, enabled: Boolean) {
        watchSettings(context.applicationContext)
        if (enabled) {
            // Registers (or re-syncs) with FCM. onRegistered fires only when that changes
            // something (first registration, new FID), not on an already-registered launch
            // (seen on the Pixel), so report the FID directly as well: this is the launch
            // heartbeat. The worker never calls register(), so the two can't feed each other,
            // and REPLACE plus the worker's delay collapse them into one request.
            FirebaseMessaging.getInstance().register()
            PushRegisterWorker.enqueue(context)
        } else {
            // With notifications off the relay must stop sending: a high-priority push that
            // posts nothing gets the app's FCM priority downgraded on Android 13+.
            // Unregistering makes the relay's next send fail UNREGISTERED, and it prunes the FID.
            FirebaseMessaging.getInstance().unregister()
        }
    }

    /**
     * Called from [com.asksakis.freegate.notifications.CameraMuteStore] on every mute change
     * so mutes toggled from a notification shade button or home-screen widget reach the relay
     * even when the process cold-started without [sync] registering [watchSettings].
     */
    fun onMutesChanged(context: Context) {
        val appContext = context.applicationContext
        if (PreferenceManager.getDefaultSharedPreferences(appContext).getBoolean("notifications_enabled", false)) {
            PushRegisterWorker.enqueue(appContext)
        }
    }

    /**
     * Re-send this phone's filter settings whenever one changes (cameras, zones, objects,
     * cooldowns, mutes), so the relay enforces what the Settings screen shows.
     */
    @Synchronized
    private fun watchSettings(appContext: Context) {
        if (settingsListener != null) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key in DevicePrefs.KEYS && p.getBoolean("notifications_enabled", false)) {
                PushRegisterWorker.enqueue(appContext)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settingsListener = listener
    }
}
