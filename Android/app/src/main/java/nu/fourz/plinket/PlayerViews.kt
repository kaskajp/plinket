package nu.fourz.plinket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.IOException

import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.media3.common.Player

@Composable
internal fun MiniPlayer(session: Session, wide: Boolean) {
    val audio = session.audio
    val song = audio.now ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Progress(audio, song, false)
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { session.show(Page.Playing) }
                    .semantics { contentDescription = "Now playing" }, verticalAlignment = Alignment.CenterVertically) {
                    Art(session, song.cover, Modifier.size(52.dp))
                    Column(Modifier.padding(horizontal = 10.dp)) {
                        TitleLine(song.title)
                        Caption(if (audio.failed) "Playback failed. Tap play to retry." else song.artist)
                    }
                }
                if (wide) Previous(audio)
                Play(audio)
                Next(audio)
                if (wide) {
                    Output()
                    if (session.page != Page.Queue) Action(Icons.AutoMirrored.Rounded.QueueMusic, "Queue") { session.show(Page.Queue) }
                }
            }
        }
    }
}

@Composable
private fun Progress(audio: Audio, song: Song, scrub: Boolean) {
    val duration = audio.duration.takeIf { it > 0 } ?: song.seconds * 1000L
    val position = audio.position
    if (!scrub) {
        if (audio.buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator({ (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        return
    }
    var drag by remember(song) { mutableStateOf<Float?>(null) }
    val shown = drag ?: position.toFloat()
    Slider(shown, { drag = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Playback position" },
        valueRange = 0f..duration.coerceAtLeast(1).toFloat(), enabled = duration > 0,
        onValueChangeFinished = { drag?.let { audio.player.seekTo(it.toLong()) }; drag = null })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Caption(clock((shown / 1000).toInt()))
        if (audio.buffering) Caption("Buffering…")
        Caption(clock((duration / 1000).toInt()))
    }
}

@Composable
private fun Play(audio: Audio) {
    val pause = audio.pausable
    FilledIconButton(audio::toggle, Modifier.size(52.dp)) {
        Icon(if (pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (pause) "Pause" else "Play", Modifier.size(32.dp))
    }
}

@Composable
private fun Previous(audio: Audio) {
    Action(Icons.Rounded.SkipPrevious, "Previous track", audio.hasPrevious || audio.position > 3000) { audio.previous() }
}

@Composable
private fun Next(audio: Audio) {
    Action(Icons.Rounded.SkipNext, "Next track", audio.hasNext) { audio.player.seekToNextMediaItem() }
}

@Composable
private fun Output() {
    val context = LocalContext.current
    Action(Icons.Rounded.SpeakerGroup, "Audio output") {
        if (Build.VERSION.SDK_INT < 34 || !MediaRouter2.getInstance(context).showSystemOutputSwitcher()) {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
    }
}

@Composable
internal fun NowPlaying(session: Session) {
    val audio = session.audio
    val song = audio.now ?: return Status("Queue is empty.", session::back)
    Column {
        Header("Now Playing", session::back) {
            Output()
            SongMenu(session, song)
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
            val side = minOf(maxHeight, maxWidth * 0.46f, 510.dp)
            if (maxWidth > 680.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    Art(session, song.cover, Modifier.size(side))
                    Column(Modifier.weight(1f, fill = false).widthIn(max = 510.dp).verticalScroll(rememberScrollState())) {
                        Controls(session, song)
                    }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Art(session, song.cover, Modifier.size(minOf(this@BoxWithConstraints.maxWidth, this@BoxWithConstraints.maxHeight * 0.5f)))
                    Controls(session, song)
                }
            }
        }
    }
}

@Composable
private fun Controls(session: Session, song: Song) {
    val audio = session.audio
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(song.title, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Star(session.catalog.favorites.songs.any { it.id == song.id }) { session.star(song) }
    }
    ArtistLink(session, song.artistId, song.artist)
    if (song.albumId == null) Caption(song.album)
    else TextButton({
        val album = session.catalog.albums.find { it.id == song.albumId }
            ?: Album(song.albumId, song.album, song.artist, cover = song.cover, artistId = song.artistId)
        session.show(Page.Record(album))
    }) { Text(song.album) }
    if (audio.failed) Status("Playback failed. Check the connection or download format.") { audio.toggle() }
    Progress(audio, song, true)
    Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Rounded.Shuffle, "Shuffle", active = audio.shuffled, click = audio::shuffle)
        Previous(audio)
        Play(audio)
        Next(audio)
        val mode = audio.repeat
        Action(if (mode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            when (mode) { Player.REPEAT_MODE_ONE -> "Repeat one"; Player.REPEAT_MODE_ALL -> "Repeat all"; else -> "Repeat off" },
            active = mode != Player.REPEAT_MODE_OFF) {
            audio.player.repeatMode = when (mode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }
    OutlinedButton({ session.show(Page.Queue) }, Modifier.fillMaxWidth()) {
        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null)
        Text("Queue", Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun Queue(session: Session) {
    val audio = session.audio
    val order = audio.order
    val songs = audio.songs
    val current = order.indexOf(audio.index)
    Column {
        Header("Queue", session::back)
        if (current < 0) return@Column Status("Queue is empty.")
        LazyColumn {
            item { GroupTitle("Now Playing") }
            item {
                val song = songs[order[current]]
                ListItem({ TitleLine(song.title, true) }, supportingContent = { Caption(song.artist) },
                    leadingContent = { Art(session, song.cover, Modifier.size(54.dp)) })
            }
            item { GroupTitle("Up Next") }
            if (current == order.lastIndex) item { Status("No more songs in the queue.") }
            items(order.size - current - 1) { offset ->
                val position = current + 1 + offset
                val index = order[position]
                val song = songs[index]
                ListItem({ TitleLine(song.title) }, Modifier.clickable { audio.jump(index) },
                    supportingContent = { Caption(song.artist) },
                    trailingContent = {
                        Row {
                            Action(Icons.Rounded.ArrowUpward, "Move up", offset > 0) { audio.move(position, position - 1) }
                            Action(Icons.Rounded.ArrowDownward, "Move down", position < order.lastIndex) { audio.move(position, position + 1) }
                            Action(Icons.Rounded.RemoveCircleOutline, "Remove from queue") { audio.player.removeMediaItem(index) }
                        }
                    })
            }
        }
    }
}
