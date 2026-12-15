package nu.fourz.plinket

import java.security.MessageDigest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class SubsonicTest {
    @Test fun defaultsToHttpsAndRetainsReverseProxyPath() {
        assertEquals("https://music.example/navidrome/", serverUrl(" music.example/navidrome/ ").toString())
    }

    @Test fun onlyLocalServersAllowPlainHttp() {
        assertEquals("music.local", serverUrl("http://music.local:4533").host)
        assertEquals("nas", serverUrl("http://nas/music").host)
        assertThrows(ServerError::class.java) { serverUrl("http://2130706433") }
        assertThrows(ServerError::class.java) { serverUrl("http://music.local.example") }
        assertEquals("192.168.1.23", serverUrl("http://192.168.1.23:4533").host)
        assertThrows(ServerError::class.java) { serverUrl("http://192.168.1.23.example") }
        assertThrows(ServerError::class.java) { serverUrl("http://172.32.0.1") }
        assertThrows(ServerError::class.java) { serverUrl("https://user:pass@music.example") }
    }

    @Test fun authenticatesEachRequestWithFreshSaltAndEscapesIds() {
        MockWebServer().use { server ->
            server.enqueue(response("""{"status":"ok","albumList2":{"album":[{"id":"a&b+","name":"First"}]}}"""))
            server.enqueue(response("""{"status":"ok","album":{"song":[{"id":7,"title":"Intro","duration":32}]}}"""))
            val client = Subsonic(musicHttpClient(), server.url("/music/"), "a+b", "pássword")
            val album = client.albums(100).single()
            val song = client.tracks(album).single()
            assertEquals("7", song.id)
            assertEquals(32, song.seconds)
            val first = server.takeRequest().requestUrl!!
            val second = server.takeRequest().requestUrl!!
            assertEquals("/music/rest/getAlbumList2", first.encodedPath)
            assertEquals("100", first.queryParameter("offset"))
            assertEquals("a+b", first.queryParameter("u"))
            assertEquals("a&b+", second.queryParameter("id"))
            assertNull(first.queryParameter("p"))
            val salt = first.queryParameter("s")!!
            assertNotEquals(salt, second.queryParameter("s"))
            val digest = MessageDigest.getInstance("MD5").digest(("pássword" + salt).toByteArray())
            assertEquals(digest.joinToString("") { "%02x".format(it) }, first.queryParameter("t"))
        }
    }

    @Test fun distinguishesAnEmptyLibraryFromAMissingPayload() {
        MockWebServer().use { server ->
            server.enqueue(response("""{"status":"ok","albumList2":{}}"""))
            server.enqueue(response("""{"status":"ok"}"""))
            val client = Subsonic(musicHttpClient(), server.url("/"), "listener", "test")
            assertTrue(client.albums(0).isEmpty())
            assertThrows(ServerError::class.java) { client.albums(0) }
        }
    }

    @Test fun rejectsAuthenticationErrorsInSuccessfulHttpResponses() {
        MockWebServer().use { server ->
            server.enqueue(response("""{"status":"failed","error":{"code":40,"message":"secret"}}"""))
            val client = Subsonic(musicHttpClient(), server.url("/"), "listener", "test")
            val error = assertThrows(ServerError::class.java) { client.ping() }
            assertTrue(error.message!!.contains("password"))
            assertFalse(error.message!!.contains("secret"))
        }
    }

    @Test fun followsPagesAndTerminatesIfServerIgnoresOffset() {
        MockWebServer().use { server ->
            val rows = (1..500).joinToString(",") { """{"id":"$it","name":"Album $it"}""" }
            val body = """{"status":"ok","albumList2":{"album":[$rows]}}"""
            server.enqueue(response(body))
            server.enqueue(response(body))
            server.enqueue(response("""{"status":"ok","albumList2":{}}"""))
            val client = Subsonic(musicHttpClient(), server.url("/"), "sample", "test")
            assertEquals(500, client.allAlbums().size)
            assertEquals("0", server.takeRequest().requestUrl!!.queryParameter("offset"))
            assertEquals("500", server.takeRequest().requestUrl!!.queryParameter("offset"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun usesArtistSortNamesAndFilesNonLettersLast() {
        MockWebServer().use { server ->
            server.enqueue(response("""{"status":"ok","artists":{"index":[{"artist":[
                {"id":"1","name":"123"},{"id":"2","name":"The Echoes","sortName":"Échoes"},
                {"id":"3","name":"North"}]}]}}"""))
            val client = Subsonic(musicHttpClient(), server.url("/"), "sample", "test")
            assertEquals(listOf("E", "N", "#"), client.artists().map { it.letter })
        }
    }

    @Test fun usesOriginalFilesAndExplicitTranscodingFormats() {
        val client = Subsonic(musicHttpClient(), serverUrl("music.example"), "sample", "test")
        assertEquals("/rest/download", client.download("track", "original").encodedPath)
        assertEquals("opus", client.download("track", "opus").queryParameter("format"))
        assertEquals("mp3", client.download("track", "mp3").queryParameter("format"))
        assertEquals("raw", client.stream("track").queryParameter("format"))
    }

    private fun response(payload: String) = MockResponse().setBody("""{"subsonic-response":$payload}""")
}
