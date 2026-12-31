package com.asksakis.freegate.push

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.lifecycle.lifecycleScope
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch

/**
 * Fork build: alerts arrive by FCM from the phylax-fcm-server relay (https://github.com/licutis/phylax-fcm-server), so the WebSocket alert
 * service never runs. Called from [com.asksakis.freegate.notifications.FrigateAlertService.updateForContext]
 * on every app launch and notification-setting change, which makes it the heartbeat too.
 */
object PushBridge {
    const val HANDLES_ALERTS = true
    private const val TAG = "PushBridge"

    // Held strongly: SharedPreferences keeps only weak references to its listeners.
    private var settingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** False when built without `app/src/fcm/google-services.json` (FirebaseInitProvider skipped init). */
    fun isFirebaseConfigured(context: Context): Boolean =
        FirebaseApp.getApps(context.applicationContext).isNotEmpty()

    fun sync(context: Context, enabled: Boolean) {
        watchSettings(context.applicationContext)
        if (!isFirebaseConfigured(context)) {
            Log.w(TAG, "Firebase not configured (missing app/src/fcm/google-services.json); skipping FCM sync")
            PushDiagnostics.recordRegistration(
                context.applicationContext,
                fidTail = null,
                result = "not configured (missing google-services.json)",
            )
            return
        }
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
     * Fork additions to Settings > Notifications: per-camera rules and overlap groups (which
     * replace the global Cameras / Zones / Objects pickers once the rules exist), and
     * "Service diagnostics" showing the push path instead of the WebSocket service.
     */
    fun decorateNotificationSettings(fragment: androidx.preference.PreferenceFragmentCompat) {
        val ctx = fragment.requireContext()
        val cameras = fragment.findPreference<androidx.preference.Preference>("notify_cameras")
        val category = cameras?.parent
        if (category != null) {
            category.addPreference(
                androidx.preference.Preference(ctx).apply {
                    key = "push_camera_rules"
                    title = "Per-camera rules"
                    summary = "Alerts, detections, objects and zones for each camera"
                    order = cameras.order - 1
                    setOnPreferenceClickListener {
                        fragment.startActivity(CameraRulesActivity.intent(ctx, CameraRulesActivity.SCREEN_RULES)); true
                    }
                },
            )
            category.addPreference(
                androidx.preference.Preference(ctx).apply {
                    key = "push_overlap_groups"
                    title = "Overlap groups"
                    summary = "Cameras that see the same area: one notification"
                    order = cameras.order - 1
                    setOnPreferenceClickListener {
                        fragment.startActivity(CameraRulesActivity.intent(ctx, CameraRulesActivity.SCREEN_GROUPS)); true
                    }
                },
            )
            // Once per-camera rules exist they decide cameras/zones/objects; the global pickers
            // would only mislead. Alerts/Detections stay: they are the default rule.
            val rulesActive = CameraRules.loadRules(ctx) != null
            listOf("notify_cameras", "notify_zones", "notify_labels").forEach {
                fragment.findPreference<androidx.preference.Preference>(it)?.isVisible = !rulesActive
            }
        }
        // Opt-in on the push build: recognised names, plates and descriptions traverse FCM.
        fragment.findPreference<androidx.preference.SwitchPreferenceCompat>(
            com.asksakis.freegate.notifications.FrigateAlertService.PREF_ENRICH_NOTIFICATIONS,
        )?.apply {
            val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
            if (!prefs.contains(key)) isChecked = false
            summary = "Add a recognised name, plate or Frigate description via FCM once it arrives"
        }
        // WebSocket-only reliability rows: high-priority FCM wakes the app without them.
        listOf("battery_optimization", "exact_alarms", "oem_background_restrictions").forEach {
            fragment.findPreference<androidx.preference.Preference>(it)?.isVisible = false
        }
        fragment.findPreference<androidx.preference.Preference>("service_diagnostics")?.apply {
            summary = "Push registration, relay health, last push"
            setOnPreferenceClickListener {
                fragment.lifecycleScope.launch {
                    val body = PushDiagnostics.report(ctx)
                    com.asksakis.freegate.ui.FreegateDialogs.builder(ctx)
                        .setTitle("Push diagnostics")
                        .setMessage(body)
                        .setPositiveButton("Close", null)
                        .show()
                }
                true
            }
        }
    }

    /**
     * Called from [com.asksakis.freegate.notifications.CameraMuteStore] on every mute change
     * so mutes toggled from a notification shade button or home-screen widget reach the relay
     * even when the process cold-started without [sync] registering [watchSettings].
     */
    fun onMutesChanged(context: Context) {
        val appContext = context.applicationContext
        if (isFirebaseConfigured(appContext) &&
            PreferenceManager.getDefaultSharedPreferences(appContext).getBoolean("notifications_enabled", false)
        ) {
            PushRegisterWorker.enqueue(appContext)
        }
    }

    /** When v2 per-camera rules are active, fetch detections if any enabled rule (or default) wants them. */
    fun wantsBackfillDetections(context: Context): Boolean? {
        val rules = CameraRules.loadRules(context) ?: return null
        val defaultDetections = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean("notify_detections", false)
        return CameraRules.wantsDetections(rules, defaultDetections)
    }

    /** When v2 per-camera rules are active, filter backfill reviews with them instead of global prefs. */
    fun evaluateBackfillReviews(
        context: Context,
        topic: String,
        envelopes: List<org.json.JSONObject>,
    ): List<com.asksakis.freegate.notifications.AlertFilter.Alert>? {
        val rules = CameraRules.loadRules(context) ?: return null
        val defaultRule = CameraRules.defaultRule(DevicePrefs.read(context))
        val parser = com.asksakis.freegate.notifications.AlertFilter(
            allowAlerts = true,
            allowDetections = true,
            cameraAllowlist = emptySet(),
        )
        return envelopes
            .mapNotNull { parser.evaluate(topic, it) }
            .filter { CameraRules.matches(it, rules, defaultRule) }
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
            if (key in DevicePrefs.KEYS &&
                isFirebaseConfigured(appContext) &&
                p.getBoolean("notifications_enabled", false)
            ) {
                PushRegisterWorker.enqueue(appContext)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settingsListener = listener
    }
}
