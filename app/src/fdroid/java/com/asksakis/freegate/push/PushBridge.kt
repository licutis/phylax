package com.asksakis.freegate.push

import android.content.Context

/**
 * Upstream builds deliver alerts over the WebSocket service; there is no push path.
 * The fcm flavor supplies the FCM implementation of this object.
 */
object PushBridge {
    const val HANDLES_ALERTS = false

    @Suppress("UNUSED_PARAMETER")
    fun sync(context: Context, enabled: Boolean) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun decorateNotificationSettings(fragment: androidx.preference.PreferenceFragmentCompat) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun onMutesChanged(context: Context) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun wantsBackfillDetections(context: Context): Boolean? = null

    @Suppress("UNUSED_PARAMETER")
    fun evaluateBackfillReviews(
        context: Context,
        topic: String,
        envelopes: List<org.json.JSONObject>,
    ): List<com.asksakis.freegate.notifications.AlertFilter.Alert>? = null
}
