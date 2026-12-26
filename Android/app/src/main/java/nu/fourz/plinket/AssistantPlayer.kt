package nu.fourz.plinket

import androidx.media3.common.Player
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class PlayerMessage(
    val type: String, val tag: String? = null, val code: String? = null, val id: String? = null, val action: String? = null,
    val expiresAt: Long = 0, val query: String? = null, val kind: String? = null,
    val itemId: String? = null, val mode: String? = null, val seconds: Int? = null,
) {
    suspend fun checkDeadline() {
        currentCoroutineContext().ensureActive()
        if (expiresAt <= System.currentTimeMillis() / 1000) unavailable()
    }
}

private fun unavailable(): Nothing = throw IOException("Command unavailable")

private fun Song.trackInfo() = buildJsonObject {
    put("id", id)
    put("title", title)
    put("artist", artist)
    put("album", album)
    put("seconds", seconds)
}

internal class AssistantLibrary(private val client: Subsonic) {
    private var songs = emptyList<Song>()
    private var albums = emptyList<Album>()
    private var playlists = emptyList<Playlist>()

    suspend fun search(message: PlayerMessage): JsonObject {
        val query = message.query?.trim()?.takeIf { it.length in 1..160 } ?: unavailable()
        songs = emptyList()
        albums = emptyList()
        playlists = emptyList()
        val result = withContext(Dispatchers.IO) { client.search(query) }
        val lists = withContext(Dispatchers.IO) {
            try { client.playlists().filter { it.name.contains(query, ignoreCase = true) }.take(10) }
            catch (_: IOException) { emptyList() }
        }
        message.checkDeadline()
        songs = result.songs.take(20)
        albums = result.albums.take(10)
        playlists = lists
        return buildJsonObject {
            put("songs", JsonArray(songs.map { it.trackInfo() }))
            put("albums", JsonArray(albums.map {
                buildJsonObject {
                    put("id", it.id)
                    put("name", it.name)
                    put("artist", it.artist)
                    put("year", it.year)
                }
            }))
            put("playlists", JsonArray(playlists.map {
                buildJsonObject { put("id", it.id); put("name", it.name) }
            }))
        }
    }

    suspend fun select(message: PlayerMessage): List<Song> {
        val id = message.itemId ?: unavailable()
        val tracks = when (message.kind) {
            "song" -> songs.filter { it.id == id }
            "album" -> {
                val album = albums.firstOrNull { it.id == id } ?: unavailable()
                withContext(Dispatchers.IO) { client.tracks(album) }
            }
            "playlist" -> {
                if (playlists.none { it.id == id }) unavailable()
                withContext(Dispatchers.IO) { client.entries(id) }
            }
            else -> unavailable()
        }
        message.checkDeadline()
        return tracks.ifEmpty { unavailable() }
    }
}

internal class AssistantPlayer(private val audio: Audio, client: Subsonic) {
    private val library = AssistantLibrary(client)

    suspend fun execute(message: PlayerMessage): JsonObject {
        message.checkDeadline()
        when (message.action) {
            "search" -> return library.search(message)
            "status" -> Unit
            "select" -> {
                val tracks = library.select(message)
                when (message.mode) {
                    "play" -> audio.play(tracks)
                    "next" -> audio.enqueue(tracks, true)
                    "append" -> audio.enqueue(tracks, false)
                    else -> unavailable()
                }
            }
            else -> transport(message)
        }
        // Media3 publishes the updated timeline and queue order from onEvents.
        yield()
        return buildJsonObject {
            put("playing", audio.pausable)
            put("buffering", audio.buffering)
            put("position", audio.player.currentPosition / 1000)
            audio.now?.let { put("current", it.trackInfo()) }
            put("upcoming", JsonArray(audio.order.drop(audio.order.indexOf(audio.index) + 1)
                .take(10).map { audio.songs[it].trackInfo() }))
            put("queueSize", audio.songs.size)
            put("shuffled", audio.shuffled)
            put("repeatMode", when (audio.repeat) {
                Player.REPEAT_MODE_ONE -> "one"
                Player.REPEAT_MODE_ALL -> "all"
                else -> "off"
            })
        }
    }

    private fun transport(message: PlayerMessage) {
        if (audio.now == null) unavailable()
        val player = audio.player
        when (message.action) {
            "pause" -> player.pause()
            "resume" -> if (!audio.pausable) audio.toggle()
            "previous" -> audio.previous()
            "next" -> if (audio.hasNext) player.seekToNextMediaItem() else unavailable()
            "seek" -> {
                val seconds = message.seconds?.takeIf { it in 0..86400 } ?: unavailable()
                player.seekTo(seconds * 1000L)
            }
            "repeat_one" -> player.repeatMode = Player.REPEAT_MODE_ONE
            "repeat_all" -> player.repeatMode = Player.REPEAT_MODE_ALL
            "repeat_off" -> player.repeatMode = Player.REPEAT_MODE_OFF
            "shuffle_on" -> if (!audio.shuffled) audio.shuffle()
            "shuffle_off" -> if (audio.shuffled) audio.shuffle()
            else -> unavailable()
        }
    }
}
