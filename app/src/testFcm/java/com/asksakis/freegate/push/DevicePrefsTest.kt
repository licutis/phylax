package com.asksakis.freegate.push

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mapping from the phone's notification settings to the relay's per-device prefs (context.md, D8). */
class DevicePrefsTest {

    companion object {
        val defaults = DevicePrefs.Snapshot(
        alerts = true, detections = false,
        cameras = emptySet(), camerasTotal = 0,
        zones = emptySet(), zonesTotal = 0,
        labels = emptySet(), labelsTotal = 0,
        cooldownGlobal = "120", cooldownCamera = "300",
        listeningSinceMs = 1_726_000_000_000L,
        mutedUntilMs = emptyMap(),
        )
    }

    private fun json(s: DevicePrefs.Snapshot): JSONObject = DevicePrefs.toJson(s)

    @Test
    fun `never-opened pickers mean no filter, sent as null`() {
        val j = json(defaults)
        assertTrue(j.isNull("cameras"))
        assertTrue(j.isNull("labels"))
        assertTrue(j.isNull("zones"))
        assertEquals(true, j.getBoolean("alerts"))
        assertEquals(false, j.getBoolean("detections"))
        assertEquals(120, j.getInt("cooldown_global_sec"))
        assertEquals(300, j.getInt("cooldown_camera_sec"))
        assertEquals(1_726_000_000.0, j.getDouble("listening_since"), 0.001)
    }

    @Test
    fun `emptied camera or label picker means none, sent as empty list`() {
        val j = json(defaults.copy(camerasTotal = 5, labelsTotal = 3))
        assertEquals(0, j.getJSONArray("cameras").length())
        assertEquals(0, j.getJSONArray("labels").length())
    }

    @Test
    fun `selections are sent as lists`() {
        val j = json(defaults.copy(cameras = setOf("driveway0"), camerasTotal = 5, labels = setOf("person", "dog"), labelsTotal = 3))
        assertEquals(listOf("driveway0"), List(j.getJSONArray("cameras").length()) { j.getJSONArray("cameras").getString(it) })
        assertEquals(setOf("dog", "person"), List(j.getJSONArray("labels").length()) { j.getJSONArray("labels").getString(it) }.toSet())
    }

    @Test
    fun `zone pairs become a per-camera map`() {
        val j = json(defaults.copy(zones = setOf("driveway0:drive", "driveway0:walk", "garage0:door"), zonesTotal = 4))
        val zones = j.getJSONObject("zones")
        assertEquals(setOf("drive", "walk"), List(zones.getJSONArray("driveway0").length()) { zones.getJSONArray("driveway0").getString(it) }.toSet())
        assertEquals(1, zones.getJSONArray("garage0").length())
        assertFalse(zones.has("backyard0"))
    }

    @Test
    fun `emptied zone picker mutes everything, like AlertFilter`() {
        val j = json(defaults.copy(zonesTotal = 4))
        assertEquals(0, j.getJSONArray("cameras").length())
    }

    @Test
    fun `unparseable cooldown counts as off`() {
        assertEquals(0, json(defaults.copy(cooldownGlobal = "x", cooldownCamera = null)).getInt("cooldown_global_sec"))
    }

    @Test
    fun `mutes are sent with their expiry in epoch seconds`() {
        val m = json(defaults.copy(mutedUntilMs = mapOf("backyard0" to 1_726_003_600_000L))).getJSONArray("muted")
        assertEquals(1, m.length())
        assertEquals("backyard0", m.getJSONObject(0).getString("camera"))
        assertEquals(1_726_003_600.0, m.getJSONObject(0).getDouble("until"), 0.001)
    }

    @Test
    fun `enrich_updates defaults to false and forwards opt-in`() {
        assertFalse(json(defaults).getBoolean("enrich_updates"))
        assertTrue(json(defaults.copy(enrichUpdates = true)).getBoolean("enrich_updates"))
    }
}
