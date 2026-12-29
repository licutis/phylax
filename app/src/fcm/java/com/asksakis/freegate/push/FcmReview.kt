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
    const val KEY_ALSO = "also"
    const val KEY_ENRICHED = "enriched"
    const val KEY_DESCRIPTION = "description"
    const val KEY_ENRICH_EVENT_ID = "enrich_event_id"

    private val passAll = AlertFilter(
        allowAlerts = true,
        allowDetections = true,
        cameraAllowlist = emptySet(),
    )

    /**
     * Cameras the relay merged into this notification (overlap groups, plan D12). Present only
     * on a merge, where `payload` is the ORIGINAL review, so the same notification is updated.
     */
    fun alsoSeenOn(data: Map<String, String>): List<String> {
        val raw = data[KEY_ALSO] ?: return emptyList()
        return try {
            val a = org.json.JSONArray(raw)
            List(a.length()) { a.getString(it) }.filter { it.isNotBlank() }
        } catch (e: org.json.JSONException) {
            // Relay-produced field; a malformed value just means no "also seen" line.
            emptyList()
        }
    }

    /** True when this push is a silent in-place enrichment update from `tracked_object_update`. */
    fun isEnrichment(data: Map<String, String>): Boolean = data[KEY_ENRICHED] == "1"

    /** Optional Frigate-generated description carried on an enrichment (or merged-after-enrichment) push. */
    fun description(data: Map<String, String>): String? =
        data[KEY_DESCRIPTION]?.takeIf { it.isNotBlank() }

    /**
     * Set only on the first enrichment that claims a review: the tracked-object id whose
     * thumbnail should replace the initial review snapshot so text and picture agree.
     */
    fun enrichEventId(data: Map<String, String>): String? =
        data[KEY_ENRICH_EVENT_ID]?.takeIf { it.isNotBlank() }

    /** Null for an unknown version/kind or a payload the parser rejects. */
    fun toAlert(data: Map<String, String>): AlertFilter.Alert? {
        if (data["v"] != VERSION || data["kind"] != KIND_REVIEW) return null
        val payload = data[KEY_PAYLOAD] ?: return null
        // AlertFilter parses a string payload itself (and drops it if it isn't JSON).
        val envelope = JSONObject().put("topic", "reviews").put("payload", payload)
        return passAll.evaluate("reviews", envelope)
    }
}
