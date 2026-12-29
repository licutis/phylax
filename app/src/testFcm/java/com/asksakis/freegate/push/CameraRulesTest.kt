package com.asksakis.freegate.push

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-camera rules + overlap groups (contract v2, plan D11/D12). */
class CameraRulesTest {

    private val rules = mapOf(
        "driveway0" to CameraRule(enabled = true, alerts = true, detections = false, labels = listOf("person", "car"), zones = listOf("drive")),
        "indoor0" to CameraRule(enabled = false, alerts = true, detections = false, labels = null, zones = null),
    )
    private val groups = listOf(OverlapGroup("front", listOf("driveway0", "garage0"), 30))

    @Test
    fun `rules and groups round-trip through their stored JSON`() {
        assertEquals(rules, CameraRules.decodeRules(CameraRules.encodeRules(rules)))
        assertEquals(groups, CameraRules.decodeGroups(CameraRules.encodeGroups(groups)))
    }

    @Test
    fun `corrupt or missing storage decodes to empty, never throws`() {
        assertTrue(CameraRules.decodeRules(null).isEmpty())
        assertTrue(CameraRules.decodeRules("{not json").isEmpty())
        assertTrue(CameraRules.decodeGroups("[1,2").isEmpty())
    }

    @Test
    fun `v2 prefs carry the default rule, every camera rule and the groups`() {
        val j = DevicePrefs.toJsonV2(
            DevicePrefsTest.defaults.copy(labels = setOf("person"), labelsTotal = 5),
            rules,
            groups,
        )
        assertEquals(2, j.getInt("version"))
        val d = j.getJSONObject("default")
        assertEquals(true, d.getBoolean("alerts"))
        assertEquals(false, d.getBoolean("detections"))
        assertEquals(listOf("person"), d.getJSONArray("labels").strings())
        assertTrue(d.isNull("zones"))

        val drive = j.getJSONObject("cameras").getJSONObject("driveway0")
        assertTrue(drive.getBoolean("enabled"))
        assertEquals(listOf("car", "person"), drive.getJSONArray("labels").strings().sorted())
        assertEquals(listOf("drive"), drive.getJSONArray("zones").strings())
        val indoor = j.getJSONObject("cameras").getJSONObject("indoor0")
        assertFalse(indoor.getBoolean("enabled"))
        assertTrue(indoor.isNull("labels"))

        val g = j.getJSONArray("overlap_groups").getJSONObject(0)
        assertEquals("front", g.getString("name"))
        assertEquals(listOf("driveway0", "garage0"), g.getJSONArray("cameras").strings())
        assertEquals(30, g.getInt("window_sec"))
        // cooldowns, listening_since, mutes and enrich_updates carry over unchanged from v1
        assertEquals(120, j.getInt("cooldown_global_sec"))
        assertEquals(0, j.getJSONArray("muted").length())
        assertFalse(j.getBoolean("enrich_updates"))
        assertTrue(
            DevicePrefs.toJsonV2(DevicePrefsTest.defaults.copy(enrichUpdates = true), rules, groups)
                .getBoolean("enrich_updates"),
        )
    }

    @Test
    fun `migration keeps today's global picks as per-camera rules`() {
        // Old global pickers: only driveway0 + garage0 selected; zone pairs for driveway0;
        // objects picker never opened.
        val migrated = CameraRules.migrate(
            allCameras = listOf("backyard0", "driveway0", "garage0"),
            snapshot = DevicePrefsTest.defaults.copy(
                cameras = setOf("driveway0", "garage0"), camerasTotal = 3,
                zones = setOf("driveway0:drive"), zonesTotal = 2,
            ),
        )
        assertFalse(migrated.getValue("backyard0").enabled)
        assertTrue(migrated.getValue("driveway0").enabled)
        assertEquals(listOf("drive"), migrated.getValue("driveway0").zones)
        assertNull(migrated.getValue("garage0").zones)
        assertNull(migrated.getValue("garage0").labels)
    }

    @Test
    fun `migration with never-opened pickers enables every camera with no filters`() {
        val migrated = CameraRules.migrate(listOf("a", "b"), DevicePrefsTest.defaults)
        assertTrue(migrated.values.all { it.enabled && it.labels == null && it.zones == null })
    }

    @Test
    fun `migration of an emptied camera picker keeps every camera silent`() {
        val migrated = CameraRules.migrate(listOf("a", "b"), DevicePrefsTest.defaults.copy(camerasTotal = 2))
        assertTrue(migrated.values.none { it.enabled })
    }

    @Test
    fun `also list parses from the FCM data and ignores junk`() {
        assertEquals(listOf("garage0"), FcmReview.alsoSeenOn(mapOf("also" to "[\"garage0\"]")))
        assertEquals(emptyList<String>(), FcmReview.alsoSeenOn(mapOf("also" to "nope")))
        assertEquals(emptyList<String>(), FcmReview.alsoSeenOn(emptyMap()))
    }

    private fun JSONArray.strings() = List(length()) { getString(it) }
}
