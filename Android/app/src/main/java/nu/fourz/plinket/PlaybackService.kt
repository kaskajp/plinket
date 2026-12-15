package nu.fourz.plinket

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.*
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import java.io.IOException

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private lateinit var library: MediaLibrarySession
    private val app get() = application as Plinket
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        library = MediaLibrarySession.Builder(this, app.audio.player, Browser()).setSessionActivity(open)
            .setBitmapLoader(ArtworkLoader(app, scope)).build()
        app.music
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        library.takeIf { controllerInfo.packageName == packageName || controllerInfo.isTrusted ||
            it.isMediaNotificationController(controllerInfo) || it.isAutoCompanionController(controllerInfo) ||
            it.isAutomotiveController(controllerInfo) }

    override fun onDestroy() {
        scope.cancel()
        library.release()
        super.onDestroy()
    }

    private fun folder(id: String, title: String, artist: String? = null, cover: String? = null) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder()
            .setTitle(title).setArtist(artist).setArtworkUri(artUri(cover)).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()).build()

    private inner class Browser : MediaLibrarySession.Callback {
        private val tracks = mutableMapOf<String, List<Song>>()
        private var account: Session? = null

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
            params: LibraryParams?) = Futures.immediateFuture(LibraryResult.ofItem(folder("root", "Plinket"), params))

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
            parentId: String, page: Int, pageSize: Int, params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val result = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            scope.launch {
                app.music.ready.await()
                val active = app.music.session
                if (active == null) {
                    result.set(LibraryResult.ofError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED))
                    return@launch
                }
                if (account !== active) {
                    tracks.clear()
                    account = active
                }
                try {
                    val items = children(active, parentId)
                    if (app.music.session !== active) result.set(LibraryResult.ofError(SessionError.ERROR_SESSION_DISCONNECTED))
                    else {
                        val start = (page.toLong() * pageSize).coerceIn(0, items.size.toLong()).toInt()
                        result.set(LibraryResult.ofItemList(items.drop(start).take(pageSize), params))
                    }
                } catch (_: IOException) { result.set(LibraryResult.ofError(SessionError.ERROR_IO)) }
            }
            return result
        }

        private suspend fun children(active: Session, id: String): List<MediaItem> {
            when (id) {
                "albums" -> active.awaitRefresh(Section.Albums)
                "playlists" -> active.awaitRefresh(Section.Playlists)
                "favorites" -> active.awaitRefresh(Section.Favorites)
            }
            val catalog = active.catalog
            fun albums(items: List<Album>) = items.map { folder("album:" + it.id, it.name, it.artist, it.cover) }
            fun playable(songs: List<Song>): List<MediaItem> {
                if (active !== app.music.session) return emptyList()
                tracks[id] = songs
                val items = songs.mapIndexed { i, song -> app.audio.mediaItem(song).buildUpon().setMediaId("$id#$i").build() }
                if (songs.isEmpty() || id == "favorites" || id == "queue") return items
                val shuffle = MediaItem.Builder().setMediaId("$id#shuffle").setMediaMetadata(MediaMetadata.Builder()
                    .setTitle("Shuffle").setIsPlayable(true).setIsBrowsable(false).build()).build()
                val play = MediaItem.Builder().setMediaId("$id#play").setMediaMetadata(MediaMetadata.Builder()
                    .setTitle("Play").setIsPlayable(true).setIsBrowsable(false).build()).build()
                return listOf(play, shuffle) + items
            }
            return when {
                id == "root" -> listOf(folder("albums", "Albums"), folder("playlists", "Playlists"),
                    folder("favorites", "Favorites"), folder("queue", "Up Next"))
                id == "albums" -> albums(catalog.albums.ordered(Sort.Added, false).take(100))
                id == "playlists" -> catalog.playlists.map { folder("mix:" + it.id, it.name, cover = it.cover) }
                id == "favorites" -> albums(catalog.favorites.albums) + playable(catalog.favorites.songs)
                id == "queue" -> playable(app.audio.order.dropWhile { it != app.audio.index }.map { app.audio.songs[it] })
                else -> {
                    val key = id.substringAfter(':')
                    val page = when {
                        id.startsWith("album:") -> Page.Record(Album(key, ""))
                        id.startsWith("mix:") -> Page.Mix(Playlist(key, "", null, "", 0, 0))
                        else -> return emptyList()
                    }
                    val songs = withContext(Dispatchers.IO) {
                        try { active.fetchDetail(page) }
                        catch (e: IOException) { active.detailFile(page).readData<MusicList>() ?: throw e }
                    }
                    playable(songs.songs)
                }
            }
        }

        override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val query = mediaItems.singleOrNull()?.requestMetadata?.searchQuery
            if (query != null) return voiceSearch(query)
            val id = mediaItems.singleOrNull()?.mediaId.orEmpty()
            val list = tracks[id.substringBeforeLast('#')]
            if (account === app.music.session && !list.isNullOrEmpty() && id.endsWith("#shuffle")) {
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(list.shuffled().map(app.audio::mediaItem), 0, 0))
            }
            val index = if (id.endsWith("#play")) 0 else id.substringAfterLast('#').toIntOrNull()
            if (account !== app.music.session || list == null || index == null || index !in list.indices) {
                return Futures.immediateFailedFuture(IllegalArgumentException("Invalid selection"))
            }
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(list.map(app.audio::mediaItem), index, 0))
        }

        private fun voiceSearch(query: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                app.music.ready.await()
                val active = app.music.session
                if (active == null) {
                    result.setException(IllegalStateException("Sign in to Plinket"))
                    return@launch
                }
                try {
                    val songs = withContext(Dispatchers.IO) {
                        val matches = active.client.search(query)
                        val album = matches.albums.firstOrNull { it.name.equals(query, true) }
                        when {
                            album != null -> active.client.tracks(album)
                            matches.songs.isNotEmpty() -> matches.songs
                            else -> matches.albums.firstOrNull()?.let(active.client::tracks).orEmpty()
                        }
                    }
                    if (app.music.session !== active || songs.isEmpty()) result.setException(IOException("No results"))
                    else result.set(MediaSession.MediaItemsWithStartPosition(songs.map(app.audio::mediaItem), 0, 0))
                } catch (e: IOException) { result.setException(e) }
            }
            return result
        }

        override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
            Futures.immediateFailedFuture(UnsupportedOperationException("Use the Plinket queue"))
    }
}
