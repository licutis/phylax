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
        FrigateAlertService.PREF_ENRICH_NOTIFICATIONS,
        CameraMuteStore.KEY, CameraMuteStore.KEY_GROUP_CAMERAS,
        CameraRules.KEY_RULES, CameraRules.KEY_GROUPS,
    )

    /** What the relay gets: v2 once per-camera rules exist (after the first migration), else v1. */
    fun forRelay(context: Context): JSONObject {
        val snapshot = read(context)
        val rules = CameraRules.loadRules(context) ?: return toJson(snapshot)
        return toJsonV2(snapshot, rules, CameraRules.loadGroups(context))
    }

    /**
     * Contract v2 (context.md): the default rule comes from the global Alerts/Detections/Objects
     * settings; every stored camera rule is sent in full, so the relay never has to merge fields.
     */
    fun toJsonV2(s: Snapshot, rules: Map<String, CameraRule>, groups: List<OverlapGroup>): JSONObject {
        val v1 = toJson(s)
        val default = JSONObject()
            .put("alerts", s.alerts)
            .put("detections", s.detections)
            .put("labels", v1.get("labels"))
            .put("zones", JSONObject.NULL)
        val cameras = JSONObject().apply { rules.forEach { (camera, r) -> put(camera, CameraRules.ruleJson(r)) } }
        val overlap = JSONArray(
            groups.map { JSONObject().put("name", it.name).put("cameras", JSONArray(it.cameras)).put("window_sec", it.windowSec) },
        )
        return JSONObject()
            .put("version", 2)
            .put("default", default)
            .put("cameras", cameras)
            .put("cooldown_global_sec", v1.get("cooldown_global_sec"))
            .put("cooldown_camera_sec", v1.get("cooldown_camera_sec"))
            .put("listening_since", v1.get("listening_since"))
            .put("muted", v1.get("muted"))
            .put("enrich_updates", v1.get("enrich_updates"))
            .put("overlap_groups", overlap)
    }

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
        val enrichUpdates: Boolean = false,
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
            // Opt-in on the FCM flavor so names, plates and descriptions only traverse FCM when enabled.
            enrichUpdates = prefs.getBoolean(FrigateAlertService.PREF_ENRICH_NOTIFICATIONS, false),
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
            .put("enrich_updates", s.enrichUpdates)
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
