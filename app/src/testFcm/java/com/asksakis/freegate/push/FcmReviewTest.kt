package com.asksakis.freegate.push

import com.asksakis.freegate.notifications.AlertFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract v1 between the phylax-fcm-server relay and the app. */
class FcmReviewTest {

    private fun data(payload: String, v: String = "1", kind: String = "review") =
        mapOf("v" to v, "kind" to kind, "payload" to payload)

    private val alertReview = """
        {"type":"new","after":{"id":"1726000000.123-abc","camera":"driveway0","severity":"alert",
         "start_time":1726000000.1,
         "data":{"objects":["person"],"zones":["driveway_occupancy"],
                 "detections":["1726000000.1-evt"],"sub_labels":[]}}}
    """.trimIndent()

    @Test
    fun `alert review maps to an Alert with the relay's fields`() {
        val alert = FcmReview.toAlert(data(alertReview))!!
        assertEquals("1726000000.123-abc", alert.id)
        assertEquals("driveway0", alert.camera)
        assertEquals(AlertFilter.Severity.ALERT, alert.severity)
        assertEquals(listOf("person"), alert.labels)
        assertEquals(listOf("driveway_occupancy"), alert.zones)
        assertEquals("/api/events/1726000000.1-evt/thumbnail.jpg", alert.thumbnailPath)
    }

    @Test
    fun `detection severity is delivered because the relay already filtered`() {
        val detection = alertReview.replace("\"severity\":\"alert\"", "\"severity\":\"detection\"")
        assertEquals(AlertFilter.Severity.DETECTION, FcmReview.toAlert(data(detection))!!.severity)
    }

    @Test
    fun `unknown contract version or kind is ignored`() {
        assertNull(FcmReview.toAlert(data(alertReview, v = "2")))
        assertNull(FcmReview.toAlert(data(alertReview, kind = "motion")))
    }

    @Test
    fun `malformed or missing payload is ignored`() {
        assertNull(FcmReview.toAlert(data("{not json")))
        assertNull(FcmReview.toAlert(mapOf("v" to "1", "kind" to "review")))
    }

    @Test
    fun `enrichment keys parse flag, description, claim event id, and folded face or plate`() {
        val enriched = """
            {"type":"new","after":{"id":"1726000000.123-abc","camera":"driveway0","severity":"alert",
             "start_time":1726000000.1,"sub_label":"Alice","recognized_license_plate":"ABC-1234",
             "data":{"objects":["person"],"zones":["drive"],"detections":["1726000000.1-evt"]}}}
        """.trimIndent()
        val msg = data(enriched) + mapOf(
            "enriched" to "1",
            "description" to "Alice walks up to the front door.",
            "enrich_event_id" to "1726000000.1-evt2",
        )
        val alert = FcmReview.toAlert(msg)!!
        assertEquals("Alice", alert.subLabel)
        assertEquals("ABC-1234", alert.plate)
        assertTrue(FcmReview.isEnrichment(msg))
        assertEquals("Alice walks up to the front door.", FcmReview.description(msg))
        assertEquals("1726000000.1-evt2", FcmReview.enrichEventId(msg))
    }

    @Test
    fun `absent or blank enrichment keys stay false or null`() {
        val plain = data(alertReview)
        assertFalse(FcmReview.isEnrichment(plain))
        assertFalse(FcmReview.isEnrichment(plain + mapOf("enriched" to "0")))
        assertNull(FcmReview.description(plain + mapOf("description" to "   ")))
        assertNull(FcmReview.enrichEventId(plain + mapOf("enrich_event_id" to "")))
    }
}
