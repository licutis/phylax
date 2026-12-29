package com.asksakis.freegate.push

import com.asksakis.freegate.notifications.AlertFilter
import org.json.JSONObject

/**
 * Contract v1 with the phylax-fcm-server relay (https://github.com/licutis/phylax-fcm-server): a data message `{v:"1", kind:"review",
 * payload:"{type, after}"}` where `after` is a trimmed Frigate review. The payload is fed
 * through the same [AlertFilter] parser the WebSocket path uses, with every gate open:
 * the relay already applied the camera / zone / severity / cooldown rules server-side.
 */
object FcmReview {
    const val VERSION = "1"
    const val KIND_REVIEW = "review"
    const val KEY_PAYLOAD = "payload"

    private val passAll = AlertFilter(
        allowAlerts = true,
        allowDetections = true,
        cameraAllowlist = emptySet(),
    )

    /** Null for an unknown version/kind or a payload the parser rejects. */
    fun toAlert(data: Map<String, String>): AlertFilter.Alert? {
        if (data["v"] != VERSION || data["kind"] != KIND_REVIEW) return null
        val payload = data[KEY_PAYLOAD] ?: return null
        // AlertFilter parses a string payload itself (and drops it if it isn't JSON).
        val envelope = JSONObject().put("topic", "reviews").put("payload", payload)
        return passAll.evaluate("reviews", envelope)
    }
}
