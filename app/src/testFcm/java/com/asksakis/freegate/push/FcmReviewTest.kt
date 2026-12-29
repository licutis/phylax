package com.asksakis.freegate.push

import com.asksakis.freegate.notifications.AlertFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
