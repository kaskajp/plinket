package nu.fourz.plinket

import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.media3.common.*
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.Serializable

@Serializable
internal data class QueueSnapshot(
    val songs: List<Song>, val index: Int, val position: Long, val shuffle: Boolean, val repeat: Int, val order: List<Int> = emptyList(),
)

@Serializable internal data class Listen(val id: String, val started: Long)

internal fun countsAsPlay(seconds: Int, heardMs: Long): Boolean =
    if (seconds <= 0) heardMs >= 240_000L else seconds > 30 && heardMs >= minOf(240_000L, seconds * 500L)

internal class Scrobbles(private val session: Session) {
    private val work = Channel<Pair<Listen, Boolean>>(Channel.UNLIMITED)
    private var current: Listen? = null
    private var heard = 0L
    private var last: Long? = null
    private var submitted = false

    init {
        session.scope.launch(Dispatchers.IO) {
            val file = File(session.cache, "scrobbles")
            fun warn() {
                session.scope.launch { session.message = "Couldn’t save pending listens on this device." }
            }
            val pending = try { file.readData<List<Listen>>().orEmpty().toMutableList() }
                catch (_: IOException) { warn(); mutableListOf() }
            fun persist() {
                try { file.saveData(pending) } catch (_: IOException) { warn() }
            }
            suspend fun flush() {
                while (pending.isNotEmpty() && isActive) {
                    val play = pending.first()
                    try { session.client.scrobble(play.id, play.started, true) }
                    catch (_: IOException) { return }
                    pending.removeAt(0)
                    persist()
                }
            }
            flush()
            for ((play, complete) in work) {
                if (complete) {
                    pending.add(play)
                    persist()
                } else {
                    try { session.client.scrobble(play.id, play.started, false) }
                    catch (_: IOException) { continue }
                }
                flush()
            }
        }
    }

    fun reset() {
        current = null
        last = null
        heard = 0
        submitted = false
    }

    fun tick(song: Song, playing: Boolean) {
        if (current?.id != song.id) reset()
        if (current == null && playing) {
            val play = Listen(song.id, System.currentTimeMillis())
            current = play
            work.trySend(play to false)
        }
        val now = SystemClock.elapsedRealtime()
        last?.let { heard += now - it }
        last = now.takeIf { playing }
        if (!submitted && countsAsPlay(song.seconds, heard)) {
            current?.let { work.trySend(it to true) }
            submitted = true
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Audio(private val app: Plinket) : Player.Listener {
    @Volatile private var session: Session? = null
    private var scrobbles: Scrobbles? = null
    private val sources = DefaultDataSource.Factory(app, OkHttpDataSource.Factory(app.http))
    private val resolver = ResolvingDataSource.Factory(sources) { spec ->
        val active = session ?: throw IOException("Signed out")
        val id = spec.uri.getQueryParameter("id") ?: throw IOException("Missing track")
        val file = active.downloads.file(id)
        val uri = if (file.isFile) Uri.fromFile(file) else Uri.parse(active.client.stream(id).toString())
        spec.withUri(uri)
    }
    val player = ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(resolver)).build().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
        setWakeMode(C.WAKE_MODE_NETWORK)
        addListener(this@Audio)
    }
    var now by mutableStateOf<Song?>(null)
        private set
    var hasPrevious by mutableStateOf(false)
        private set
    var hasNext by mutableStateOf(false)
        private set
    var pausable by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
        private set
    var shuffled by mutableStateOf(false)
        private set
    var order by mutableStateOf<List<Int>>(emptyList())
        private set
    var index by mutableIntStateOf(0)
        private set
    var songs by mutableStateOf<List<Song>>(emptyList())
        private set
    private var saves: Channel<QueueSnapshot>? = null
    private var timer: Job? = null
    private var failures = 0

    suspend fun attach(active: Session) {
        val file = File(active.cache, "queue")
        val snapshot = withContext(Dispatchers.IO) { file.readData<QueueSnapshot>() }
        session = active
        scrobbles = Scrobbles(active)
        val channel = Channel<QueueSnapshot>(Channel.CONFLATED)
        saves = channel
        active.scope.launch(Dispatchers.IO) {
            for (record in channel) {
                try { file.saveData(record) }
                catch (_: IOException) { withContext(Dispatchers.Main) { active.message = "Couldn’t save the queue." } }
            }
        }
        if (snapshot != null && snapshot.index in snapshot.songs.indices) {
            player.setMediaItems(snapshot.songs.map(::mediaItem), snapshot.index, snapshot.position)
            if (snapshot.shuffle && snapshot.order.sorted() == snapshot.songs.indices.toList()) applyOrder(snapshot.order)
            player.shuffleModeEnabled = snapshot.shuffle
            player.repeatMode = snapshot.repeat
        }
    }

    fun detach() {
        timer?.cancel()
        saves?.close()
        saves = null
        session = null
        scrobbles = null
        player.stop()
        player.clearMediaItems()
        player.shuffleModeEnabled = false
        player.repeatMode = Player.REPEAT_MODE_OFF
        playing = false
        failed = false
        buffering = false
        position = 0
        now = null
        songs = emptyList()
        order = emptyList()
    }

    fun mediaItem(song: Song): MediaItem {
        val uri = Uri.Builder().scheme("plinket").authority("track").appendQueryParameter("id", song.id).build()
        return MediaItem.Builder().setMediaId("song:" + song.id).setUri(uri).setTag(song)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist)
                .setArtworkUri(artUri(song.cover)).setAlbumTitle(song.album).setIsPlayable(true).setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()
    }

    fun play(tracks: List<Song>, start: Int = 0, shuffle: Boolean = false) {
        if (start !in tracks.indices) return
        failures = 0
        player.shuffleModeEnabled = shuffle
        val first = if (shuffle) tracks.indices.random() else start
        player.setMediaItems(tracks.map(::mediaItem), first, 0)
        if (shuffle) applyOrder(listOf(first) + tracks.indices.filterNot { it == first }.shuffled())
        player.prepare()
        player.play()
    }

    fun enqueue(tracks: List<Song>, next: Boolean) {
        if (player.mediaItemCount == 0) return play(tracks)
        val before = order
        val at = if (next) player.currentMediaItemIndex + 1 else player.mediaItemCount
        player.addMediaItems(at, tracks.map(::mediaItem))
        if (player.shuffleModeEnabled) {
            val other = before.map { if (it >= at) it + tracks.size else it }.toMutableList()
            val insertion = if (next) other.indexOf(player.currentMediaItemIndex) + 1 else other.size
            other.addAll(insertion, tracks.indices.map { it + at })
            applyOrder(other)
        }
    }

    private fun applyOrder(values: List<Int>) {
        player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
            values.toIntArray(), System.nanoTime()))
    }

    fun move(from: Int, to: Int) {
        if (from !in order.indices || to !in order.indices || minOf(from, to) <= order.indexOf(index)) return
        if (!shuffled) player.moveMediaItem(from, to)
        else applyOrder(order.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun jump(to: Int) {
        if (to !in songs.indices) return
        failures = 0
        player.seekToDefaultPosition(to)
        player.prepare()
        player.play()
    }

    fun toggle() {
        if (player.playWhenReady && !failed && player.playbackState != Player.STATE_ENDED) {
            player.pause()
            return
        }
        failures = 0
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        player.prepare()
        player.play()
    }

    fun shuffle() {
        if (!shuffled && songs.isNotEmpty()) applyOrder(listOf(index) + songs.indices.filterNot { it == index }.shuffled())
        player.shuffleModeEnabled = !shuffled
    }

    fun previous() {
        if (player.currentPosition > 3000L || !hasPrevious) player.seekTo(0)
        else player.seekToPreviousMediaItem()
    }

    override fun onPlayerError(error: PlaybackException) {
        val active = session ?: return
        val title = now?.title ?: return
        failures++
        active.message = "Couldn’t play “$title”."
        if (!player.playWhenReady || failures >= player.mediaItemCount || !player.hasNextMediaItem()) return
        active.scope.launch(Dispatchers.Main) {
            if (player.playerError !== error || !player.playWhenReady) return@launch
            player.seekToNextMediaItem()
            player.prepare()
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        scrobbles?.reset()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (session == null) return
        if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
            songs = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).localConfiguration?.tag as Song }
            val timeline = player.currentTimeline
            val shuffle = player.shuffleModeEnabled
            order = buildList {
                var i = timeline.getFirstWindowIndex(shuffle)
                while (i != C.INDEX_UNSET && size < timeline.windowCount) {
                    add(i)
                    i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
                }
            }
        }
        index = player.currentMediaItemIndex
        now = songs.getOrNull(index)
        hasPrevious = player.hasPreviousMediaItem()
        hasNext = player.hasNextMediaItem()
        pausable = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null
        playing = player.isPlaying
        if (playing) failures = 0
        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED && now != null) {
            session?.scope?.launch(Dispatchers.Main) {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.pause()
                    player.seekToDefaultPosition()
                }
            }
        }
        buffering = player.playbackState == Player.STATE_BUFFERING
        failed = player.playerError != null
        repeat = player.repeatMode
        shuffled = player.shuffleModeEnabled
        tick()
        save()
        if (!playing) timer?.cancel()
        else if (timer?.isActive != true) timer = session?.scope?.launch {
            var ticks = 0
            while (isActive) {
                delay(500)
                tick()
                if (++ticks % 10 == 0) save()
            }
        }
    }

    private fun tick() {
        duration = player.duration
        position = player.currentPosition.coerceAtLeast(0)
        now?.let { scrobbles?.tick(it, playing) }
    }

    fun save() {
        if (songs.isNotEmpty()) saves?.trySend(QueueSnapshot(songs, index, player.currentPosition, shuffled, repeat, if (shuffled) order else emptyList()))
    }
}
