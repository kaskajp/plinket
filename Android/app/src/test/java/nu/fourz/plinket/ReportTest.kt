package nu.fourz.plinket

import java.io.IOException
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    private val draft = ProblemReport("98d87f91-78e1-4f3e-ace8-b1e094401609", "Summary", "Details",
        emptyList(), "Android", "17", "0.2.0", "sv-SE")

    @Test fun sendsOnlyDeclaredReportFieldsAndRequiresMatchingReceipt() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"${draft.id}"}"""))
            submitReport(musicHttpClient(), draft, server.url("/report").toString())
            val request = server.takeRequest()
            assertEquals("/report", request.path)
            val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(setOf("title", "details", "screenshots", "id", "platform", "osVersion", "appVersion", "locale"), payload.keys)
            assertEquals("Android", payload.getValue("platform").jsonPrimitive.content)
            assertTrue(payload.getValue("screenshots").jsonArray.isEmpty())
        }
    }

    @Test fun rejectsWrongReceiptAndRetriesSameDraftWithoutDuplicatingItsId() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"wrong"}"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"${draft.id}"}"""))
            val url = server.url("/report").toString()
            assertThrows(IOException::class.java) { submitReport(musicHttpClient(), draft, url) }
            submitReport(musicHttpClient(), draft, url)
            assertEquals(server.takeRequest().body.readUtf8(), server.takeRequest().body.readUtf8())
        }
    }
}
