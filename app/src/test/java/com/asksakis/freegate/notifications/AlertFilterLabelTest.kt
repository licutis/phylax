package com.asksakis.freegate.notifications

import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AlertFilterLabelTest {

    private fun review(vararg objects: String): JSONObject {
        val after = JSONObject()
            .put("id", "r1")
            .put("camera", "driveway0")
            .put("severity", "alert")
            .put("data", JSONObject().put("objects", org.json.JSONArray(objects.toList())))
        return JSONObject().put("payload", JSONObject().put("type", "new").put("after", after))
    }

    private fun filter(labels: Set<String>, pickerOpened: Boolean) = AlertFilter(
        allowAlerts = true,
        allowDetections = true,
        cameraAllowlist = emptySet(),
        labelAllowlist = labels,
        labelPickerOpened = pickerOpened,
    )

    @Test
    fun `picker never opened lets every label through`() {
        assertNotNull(filter(emptySet(), pickerOpened = false).evaluate("reviews", review("dog")))
    }

    @Test
    fun `allowlist passes a review with any listed label`() {
        val f = filter(setOf("person"), pickerOpened = true)
        assertNotNull(f.evaluate("reviews", review("person")))
        assertNotNull(f.evaluate("reviews", review("dog", "person")))
    }

    @Test
    fun `allowlist drops a review with no listed label`() {
        assertNull(filter(setOf("person"), pickerOpened = true).evaluate("reviews", review("dog")))
    }

    @Test
    fun `empty allowlist after the picker was opened mutes everything`() {
        assertNull(filter(emptySet(), pickerOpened = true).evaluate("reviews", review("person")))
    }
}
