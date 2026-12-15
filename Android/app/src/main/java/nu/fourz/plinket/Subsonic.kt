package nu.fourz.plinket

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.toByteString

internal class ServerError(message: String) : IOException(message)

internal fun serverUrl(address: String): HttpUrl {
    val input = address.trim()
    if (input.isEmpty() || input.startsWith("/") || ":///" in input) {
        throw ServerError("Enter the server’s host name or IP address.")
    }
    val url = (if ("://" in input) input else "https://$input").toHttpUrlOrNull()
    if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || '\\' in input
    ) throw ServerError("Enter a server address without credentials, a query or a fragment.")
    if (!url.isHttps && !isLocalAddress(url.host)) {
        throw ServerError("Use HTTPS for remote servers. HTTP is available for local hosts and private addresses.")
    }
    return url
}

private fun isLocalAddress(host: String): Boolean {
    if (host == "::1" || host.endsWith(".local")) return true
    if (host.matches(Regex("[a-z][a-z0-9-]*")) && !host.startsWith("0x")) return true
    if (':' in host) return host.startsWith("fc") || host.startsWith("fd") || host.substringBefore(':').toIntOrNull(16) in 0xfe80..0xfebf
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = parts.map {
        val n = it.toIntOrNull() ?: return false
        if (n !in 0..255 || it != n.toString()) return false
        n
    }
    val (first, second) = octets
    return first == 10 || first == 127 || first == 192 && second == 168 ||
        first == 172 && second in 16..31 || first == 169 && second == 254 ||
        first == 100 && second in 64..127
}

internal fun musicHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .build()

internal class Subsonic(
    private val http: OkHttpClient,
    val base: HttpUrl,
    val user: String,
    private val password: String,
) {
    companion object {
        const val PAGE_SIZE = 500
        private val random = SecureRandom()
    }

    private fun url(method: String, vararg params: Pair<String, String>): HttpUrl {
        val salt = ByteArray(8).also(random::nextBytes).toByteString().hex()
        val token = MessageDigest.getInstance("MD5").digest((password + salt).toByteArray()).toByteString().hex()
        val builder = base.newBuilder().addPathSegment("rest").addPathSegment(method)
            .addQueryParameter("u", user).addQueryParameter("s", salt).addQueryParameter("t", token)
            .addQueryParameter("v", "1.16.1").addQueryParameter("c", "plinket").addQueryParameter("f", "json")
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    private fun request(method: String, vararg params: Pair<String, String>): JsonObject {
        val request = Request.Builder().url(url(method, *params)).build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ServerError("Server returned HTTP " + response.code + ". Check the address and try again.")
            val body = response.body?.string() ?: invalidResponse()
            val envelope = try {
                (Json.parseToJsonElement(body) as? JsonObject)?.get("subsonic-response") as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: invalidResponse()
            when (envelope.text("status")) {
                "ok" -> envelope
                "failed" -> {
                    val code = (envelope["error"] as? JsonObject)?.text("code")
                    if (code == "40") throw ServerError("Check your username and password.")
                    throw ServerError("Your server rejected the request. Check the account and server settings.")
                }
                else -> invalidResponse()
            }
        }
    }

    fun ping() { request("ping") }

    fun albums(offset: Int): List<Album> {
        val response = request("getAlbumList2", "type" to "newest", "size" to PAGE_SIZE.toString(), "offset" to offset.toString())
        return response.rows("albumList2", "album").map { it.album() }
    }

    fun allAlbums(): List<Album> {
        val result = linkedMapOf<String, Album>()
        var offset = 0
        do {
            val page = albums(offset)
            val previous = result.size
            page.forEach { result[it.id] = it }
            offset += page.size
        } while (page.size == PAGE_SIZE && result.size > previous)
        return result.values.toList()
    }

    fun tracks(album: Album): List<Song> = request("getAlbum", "id" to album.id)
        .rows("album", "song").map { it.song(album) }

    fun artists() = request("getArtists").rows("artists", "index")
        .flatMap { it.list("artist") }.map { it.artist() }.sortedWith(compareBy({ it.letter == "#" }, { it.letter }, { it.sortKey.lowercase() }))

    fun discography(id: String) = request("getArtist", "id" to id).rows("artist", "album")
        .map { it.album() }.ordered(Sort.Year, true)

    fun playlists() = request("getPlaylists").rows("playlists", "playlist").map {
        Playlist(it.required("id"), it.required("name"), it.text("coverArt"), it.text("comment").orEmpty(),
            it.number("songCount") ?: 0, it.number("duration") ?: 0)
    }

    fun entries(id: String) = request("getPlaylist", "id" to id).rows("playlist", "entry").map { it.song() }
    fun favorites() = request("getStarred2").collection("starred2")
    fun search(query: String) = request("search3", "query" to query, "artistCount" to "20",
        "albumCount" to "20", "songCount" to "50").collection("searchResult3")

    fun favorite(key: String, id: String, add: Boolean) {
        request(if (add) "star" else "unstar", key to id)
    }

    fun scrobble(id: String, time: Long, submission: Boolean) {
        request("scrobble", "id" to id, "time" to time.toString(), "submission" to submission.toString())
    }

    fun cover(id: String) = url("getCoverArt", "id" to id, "size" to "512")
    fun stream(id: String) = url("stream", "id" to id, "format" to "raw")
    fun download(id: String, format: String) = if (format == "original") url("download", "id" to id)
        else url("stream", "id" to id, "format" to format)
}

private fun JsonObject.number(name: String) = text(name)?.toIntOrNull()
private fun JsonObject.tags(name: String) = (get(name) as? JsonArray).orEmpty().mapNotNull {
    (if (it is JsonObject) it.text("name") else (it as? JsonPrimitive)?.contentOrNull)?.trim()?.ifEmpty { null }
}
private fun JsonObject.album() = Album(
    required("id"), required("name"), text("artist").orEmpty(), number("year")?.takeIf { it > 0 },
    text("coverArt"), text("artistId"), (tags("genres") + listOfNotNull(text("genre")?.trim())).distinct(),
    tags("moods"), number("userRating"), text("created").timestamp(), text("played").timestamp(), text("sortName"),
)
private fun JsonObject.artist() = Artist(required("id"), required("name"), text("coverArt"), number("albumCount"), text("sortName"))
private fun JsonObject.song(album: Album? = null) = Song(
    required("id"), required("title"), text("artist") ?: album?.artist.orEmpty(), (number("duration") ?: 0).coerceAtLeast(0),
    text("album") ?: album?.name.orEmpty(), text("albumId") ?: album?.id, text("artistId") ?: album?.artistId,
    text("coverArt") ?: album?.cover, number("discNumber") ?: 1, number("track"),
)
private fun JsonObject.collection(key: String) = MusicList(
    rows(key, "artist").map { it.artist() }, rows(key, "album").map { it.album() }, rows(key, "song").map { it.song() },
)

private fun invalidResponse(): Nothing = throw ServerError("Expected a Subsonic response. Check your server address.")
private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.required(name: String): String = text(name)?.takeIf { it.isNotBlank() } ?: invalidResponse()

private fun JsonObject.rows(parent: String, child: String): List<JsonObject> {
    val payload = this[parent] as? JsonObject ?: invalidResponse()
    return payload.list(child)
}

private fun JsonObject.list(child: String): List<JsonObject> {
    val list = this[child] ?: return emptyList()
    if (list == JsonNull) return emptyList()
    return (list as? JsonArray ?: invalidResponse()).map { it as? JsonObject ?: invalidResponse() }
}
