package nu.fourz.plinket

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AssistantPlayerTest {
    @Test fun onlyCurrentMatchesCanBeSelectedAndPrivateFieldsStayLocal() {
        MockWebServer().use { server ->
            fun reply(json: String) = server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok",$json}}"""))
            reply(""""searchResult3":{"song":[{"id":"a","title":"North","coverArt":"private-art"}],"album":[{"id":"b","name":"Evening"}]}""")
            reply(""""playlists":{"playlist":[{"id":"c","name":"Evening drive","comment":"private-note"}]}""")
            reply(""""album":{"song":[{"id":"d","title":"South"}]}""")
            reply(""""searchResult3":{}""")
            reply(""""playlists":{}""")
            val library = AssistantLibrary(Subsonic(musicHttpClient(), server.url("/"), "private-name", "private-password"))
            val command = PlayerMessage("command", query = "Evening", expiresAt = System.currentTimeMillis() / 1000 + 100)
            val result = runBlocking { library.search(command) }
            assertTrue(result.toString().contains("Evening drive"))
            assertFalse(result.toString().contains("private-"))
            val album = command.copy(kind = "album", itemId = "b")
            assertEquals("South", runBlocking { library.select(album) }.single().title)
            assertThrows(IOException::class.java) { runBlocking { library.select(command.copy(kind = "song", itemId = "a", expiresAt = 0)) } }
            runBlocking { library.search(command.copy(query = "Unknown")) }
            assertThrows(IOException::class.java) { runBlocking { library.select(album) } }
            assertEquals(5, server.requestCount)
        }
    }
}
