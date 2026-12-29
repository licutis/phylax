package com.asksakis.freegate.push

import android.content.Context
import com.asksakis.freegate.notifications.FrigateConfigFetcher
import org.json.JSONException
import org.json.JSONObject

/** What each camera can filter on, read from Frigate's `/api/config`. */
data class CameraOptions(val zones: List<String>, val labels: List<String>) {
    companion object {
        /** Camera name → its zones and tracked object labels; empty on any fetch/parse failure. */
        suspend fun fetch(context: Context, baseUrl: String): Map<String, CameraOptions> {
            val body = FrigateConfigFetcher(context).fetchConfigBody(baseUrl) ?: return emptyMap()
            return parse(body)
        }

        fun parse(body: String): Map<String, CameraOptions> = try {
            val cameras = JSONObject(body).optJSONObject("cameras") ?: JSONObject()
            cameras.keys().asSequence().sorted().associateWith { name ->
                val cam = cameras.getJSONObject(name)
                val zones = cam.optJSONObject("zones")?.keys()?.asSequence()?.sorted()?.toList().orEmpty()
                val track = cam.optJSONObject("objects")?.optJSONArray("track")
                val labels = if (track == null) emptyList() else List(track.length()) { track.getString(it) }.sorted()
                CameraOptions(zones, labels)
            }
        } catch (e: JSONException) {
            // Frigate answered with something that isn't its config; the screen shows the error.
            emptyMap()
        }
    }
}
