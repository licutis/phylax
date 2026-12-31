package com.asksakis.freegate.push

import android.content.Context
import android.util.Log
import androidx.preference.PreferenceManager
import com.asksakis.freegate.notifications.AlertFilter
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One camera's own notification rule (plan D11). `labels`/`zones`: null = all, empty = none.
 * A camera with no stored rule uses the default rule (the global Alerts/Detections/Objects
 * settings), so only the exceptions need configuring.
 */
data class CameraRule(
    val enabled: Boolean,
    val alerts: Boolean,
    val detections: Boolean,
    val labels: List<String>?,
    val zones: List<String>?,
)

/** Cameras that see the same area: same-object alerts within the window merge (plan D12). */
data class OverlapGroup(val name: String, val cameras: List<String>, val windowSec: Int)

/** Storage for per-camera rules and overlap groups (fcm flavor only). */
object CameraRules {
    const val KEY_RULES = "notify_camera_rules_v1"
    const val KEY_GROUPS = "notify_overlap_groups_v1"
    private const val TAG = "CameraRules"

    /** Null until the per-camera screen has run the migration once; DevicePrefs sends v1 until then. */
    fun loadRules(context: Context): Map<String, CameraRule>? =
        PreferenceManager.getDefaultSharedPreferences(context).getString(KEY_RULES, null)?.let(::decodeRules)

    fun saveRules(context: Context, rules: Map<String, CameraRule>) =
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(KEY_RULES, encodeRules(rules)).apply()

    fun loadGroups(context: Context): List<OverlapGroup> =
        decodeGroups(PreferenceManager.getDefaultSharedPreferences(context).getString(KEY_GROUPS, null))

    fun saveGroups(context: Context, groups: List<OverlapGroup>) =
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(KEY_GROUPS, encodeGroups(groups)).apply()

    /**
     * First run of the per-camera screen: turn today's global camera/zone picks into rules so
     * switching to v2 changes nothing the user sees. Same semantics as AlertFilter: a picker
     * never opened means "no filter"; an opened camera picker enables only its selection.
     */
    fun migrate(allCameras: List<String>, snapshot: DevicePrefs.Snapshot): Map<String, CameraRule> {
        val zonesByCamera = snapshot.zones.groupBy({ it.substringBefore(':') }, { it.substringAfter(':') })
        return allCameras.associateWith { camera ->
            val enabled = when {
                snapshot.cameras.isNotEmpty() -> camera in snapshot.cameras
                snapshot.camerasTotal > 0 -> false // picker opened and emptied: nothing notifies
                else -> true
            }
            CameraRule(
                enabled = enabled,
                alerts = snapshot.alerts,
                detections = snapshot.detections,
                labels = null, // objects stay on the default rule
                zones = zonesByCamera[camera]?.sorted(),
            )
        }
    }

    fun encodeRules(rules: Map<String, CameraRule>): String = JSONObject().apply {
        rules.forEach { (camera, r) -> put(camera, ruleJson(r)) }
    }.toString()

    fun ruleJson(r: CameraRule): JSONObject = JSONObject()
        .put("enabled", r.enabled)
        .put("alerts", r.alerts)
        .put("detections", r.detections)
        .put("labels", r.labels?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("zones", r.zones?.let { JSONArray(it) } ?: JSONObject.NULL)

    fun decodeRules(raw: String?): Map<String, CameraRule> {
        if (raw == null) return emptyMap()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { camera ->
                val r = o.getJSONObject(camera)
                CameraRule(
                    enabled = r.getBoolean("enabled"),
                    alerts = r.getBoolean("alerts"),
                    detections = r.getBoolean("detections"),
                    labels = r.optJSONArray("labels")?.strings(),
                    zones = r.optJSONArray("zones")?.strings(),
                )
            }
        } catch (e: JSONException) {
            // Only our own writer produces this; a corrupt value is dropped and re-migrated.
            Log.w(TAG, "Discarding unreadable camera rules: ${e.message}")
            emptyMap()
        }
    }

    fun encodeGroups(groups: List<OverlapGroup>): String = JSONArray(
        groups.map { JSONObject().put("name", it.name).put("cameras", JSONArray(it.cameras)).put("window_sec", it.windowSec) },
    ).toString()

    fun decodeGroups(raw: String?): List<OverlapGroup> {
        if (raw == null) return emptyList()
        return try {
            val a = JSONArray(raw)
            List(a.length()) { i ->
                val g = a.getJSONObject(i)
                OverlapGroup(g.getString("name"), g.getJSONArray("cameras").strings(), g.getInt("window_sec"))
            }
        } catch (e: JSONException) {
            Log.w(TAG, "Discarding unreadable overlap groups: ${e.message}")
            emptyList()
        }
    }

    /** Default v2 rule derived from global Alerts/Detections/Objects prefs for cameras with no rule. */
    fun defaultRule(snapshot: DevicePrefs.Snapshot): CameraRule {
        val labels: List<String>? = when {
            snapshot.labels.isNotEmpty() -> snapshot.labels.sorted()
            snapshot.labelsTotal > 0 -> emptyList()
            else -> null
        }
        return CameraRule(
            enabled = true,
            alerts = snapshot.alerts,
            detections = snapshot.detections,
            labels = labels,
            zones = null,
        )
    }

    /** True when the default rule or any enabled per-camera rule asks for detections. */
    fun wantsDetections(rules: Map<String, CameraRule>, defaultDetections: Boolean): Boolean =
        defaultDetections || rules.values.any { it.enabled && it.detections }

    /**
     * Evaluate [alert] against v2 per-camera [rules] (falling back to [defaultRule] for unlisted
     * cameras), mirroring phylax-fcm-server's per-device v2 filter including ONVIF sub-labels.
     */
    fun matches(
        alert: AlertFilter.Alert,
        rules: Map<String, CameraRule>,
        defaultRule: CameraRule,
    ): Boolean {
        val rule = rules[alert.camera] ?: defaultRule
        if (!rule.enabled) return false
        val severityAllowed = when (alert.severity) {
            AlertFilter.Severity.ALERT -> rule.alerts
            AlertFilter.Severity.DETECTION -> rule.detections
        }
        if (!severityAllowed) return false
        if (!labelsMatch(alert.labels, rule.labels)) return false
        if (!zonesMatch(alert.zones, alert.labels, rule.zones)) return false
        return true
    }

    private fun labelsMatch(objects: List<String>, allowed: List<String>?): Boolean {
        if (allowed == null) return true
        if (objects.any { it.endsWith(": onvif_bell") }) return true
        if (allowed.isEmpty()) return false
        return objects.any { raw -> raw in allowed || raw.substringBefore(':').trim() in allowed }
    }

    private fun zonesMatch(zones: List<String>, objects: List<String>, allowed: List<String>?): Boolean {
        if (allowed == null) return true
        if (objects.any { it.contains(": onvif_") }) return true
        if (allowed.isEmpty()) return false
        return zones.any { it in allowed }
    }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
}
