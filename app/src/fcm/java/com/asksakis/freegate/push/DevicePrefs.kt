package com.asksakis.freegate.push

import android.content.Context
import androidx.preference.PreferenceManager
import com.asksakis.freegate.notifications.CameraMuteStore
import com.asksakis.freegate.notifications.FrigateAlertService
import org.json.JSONArray
import org.json.JSONObject

/**
 * This phone's notification settings, as the relay's per-device `prefs` (contract v1,
 * decision D8). The phone's Settings screen is the control; the relay enforces it. The
 * semantics mirror [com.asksakis.freegate.notifications.AlertFilter] exactly, including the
 * "picker never opened = no filter, emptied = none" split.
 */
object DevicePrefs {

    /** Keys whose change must be re-sent to the relay. */
    val KEYS = setOf(
        "notify_alerts", "notify_detections",
        "notify_cameras", "notify_cameras_total",
        "notify_zones", "notify_zones_total",
        "notify_labels", "notify_labels_total",
        "notify_cooldown_global", "notify_cooldown_camera",
        FrigateAlertService.PREF_LISTENING_SINCE_MS,
        CameraMuteStore.KEY, CameraMuteStore.KEY_GROUP_CAMERAS,
    )

    data class Snapshot(
        val alerts: Boolean,
        val detections: Boolean,
        val cameras: Set<String>,
        val camerasTotal: Int,
        val zones: Set<String>,
        val zonesTotal: Int,
        val labels: Set<String>,
        val labelsTotal: Int,
        val cooldownGlobal: String?,
        val cooldownCamera: String?,
        val listeningSinceMs: Long,
        val mutedUntilMs: Map<String, Long>,
    )

    fun read(context: Context): Snapshot {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val mutes = CameraMuteStore.getInstance(context)
        val groups = mutes.loadGroupCameras()
        val mutedUntil = mutableMapOf<String, Long>()
        for ((key, until) in mutes.activeMutes()) {
            val cameras = when (key.kind) {
                CameraMuteStore.Kind.CAMERA -> listOf(key.name)
                CameraMuteStore.Kind.GROUP -> groups[key.name].orEmpty()
            }
            for (camera in cameras) mutedUntil.merge(camera, until, ::maxOf)
        }
        return Snapshot(
            alerts = prefs.getBoolean("notify_alerts", true),
            detections = prefs.getBoolean("notify_detections", false),
            cameras = prefs.getStringSet("notify_cameras", emptySet()).orEmpty(),
            camerasTotal = prefs.getInt("notify_cameras_total", 0),
            zones = prefs.getStringSet("notify_zones", emptySet()).orEmpty(),
            zonesTotal = prefs.getInt("notify_zones_total", 0),
            labels = prefs.getStringSet("notify_labels", emptySet()).orEmpty(),
            labelsTotal = prefs.getInt("notify_labels_total", 0),
            cooldownGlobal = prefs.getString("notify_cooldown_global", "0"),
            cooldownCamera = prefs.getString("notify_cooldown_camera", "0"),
            listeningSinceMs = prefs.getLong(FrigateAlertService.PREF_LISTENING_SINCE_MS, 0L),
            mutedUntilMs = mutedUntil,
        )
    }

    fun toJson(s: Snapshot): JSONObject {
        // AlertFilter: an emptied zone picker drops every review, so that device wants nothing.
        val zonesMuteAll = s.zones.isEmpty() && s.zonesTotal > 0
        val zones: Any = if (s.zones.isEmpty()) {
            JSONObject.NULL
        } else {
            JSONObject().apply {
                s.zones.groupBy({ it.substringBefore(':') }, { it.substringAfter(':') })
                    .forEach { (camera, names) -> put(camera, JSONArray(names.sorted())) }
            }
        }
        return JSONObject()
            .put("alerts", s.alerts)
            .put("detections", s.detections)
            .put("cameras", if (zonesMuteAll) JSONArray() else allowlist(s.cameras, s.camerasTotal))
            .put("zones", zones)
            .put("labels", allowlist(s.labels, s.labelsTotal))
            .put("cooldown_global_sec", s.cooldownGlobal?.toIntOrNull() ?: 0)
            .put("cooldown_camera_sec", s.cooldownCamera?.toIntOrNull() ?: 0)
            .put("listening_since", s.listeningSinceMs / 1000.0)
            .put(
                "muted",
                JSONArray(
                    s.mutedUntilMs.map { (camera, until) ->
                        JSONObject().put("camera", camera).put("until", until / 1000.0)
                    },
                ),
            )
    }

    /** Never-opened picker → null (no filter); opened and emptied → [] (none). */
    private fun allowlist(selected: Set<String>, total: Int): Any = when {
        selected.isNotEmpty() -> JSONArray(selected.sorted())
        total > 0 -> JSONArray()
        else -> JSONObject.NULL
    }
}
