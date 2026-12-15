package nu.fourz.plinket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items

@Composable
internal fun Albums(session: Session) {
    val prefs = session.preferences
    var sort by rememberSaveable { mutableStateOf(Sort.valueOf(prefs.getString("sort", "Added")!!)) }
    var ascending by rememberSaveable { mutableStateOf(prefs.getBoolean("ascending", sort.ascending)) }
    fun choose(value: Sort, direction: Boolean) {
        sort = value
        ascending = direction
        prefs.edit().putString("sort", value.name).putBoolean("ascending", direction).apply()
    }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var mood by rememberSaveable { mutableStateOf<String?>(null) }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var minimum by rememberSaveable { mutableIntStateOf(0) }
    val filter = AlbumFilter(genre, mood, favorites, minimum)
    val all = session.catalog.albums
    val starred = session.catalog.favorites.albums
    val albums = remember(all, starred, filter, sort, ascending) {
        val ids = starred.map { it.id }.toSet()
        all.filter { filter.matches(it, ids) }.ordered(sort, ascending)
    }
    val genres = remember(all) { tags(all.flatMap { it.genres }) }
    val moods = remember(all) { tags(all.flatMap { it.moods }) }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Choice(sort.label, Sort.entries, sort, { it.label }) { choose(it, it.ascending) }
        Action(if (ascending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
            if (ascending) "Sort descending" else "Sort ascending") { choose(sort, !ascending) }
        Choice(genre ?: "Genre", genres, genre, { it ?: "All genres" }) { genre = it }
        Choice(mood ?: "Mood", moods, mood, { it ?: "All moods" }) { mood = it }
        Choice(if (minimum == 0) "Rating" else "★ $minimum+", (0..5).toList(), minimum,
            { if (it == 0) "Any rating" else "★".repeat(it) + " and up" }) { minimum = it }
        FilterChip(favorites, { favorites = !favorites }, { Text("Favorites only") })
        if (filter != AlbumFilter()) TextButton({ genre = null; mood = null; minimum = 0; favorites = false }) {
            Text("Clear filters")
        }
    }
    if (!session.busy(Section.Albums) || all.isNotEmpty()) {
        val count = albums.size
        Status(when (count) { 0 -> "No matching albums"; 1 -> "1 album"; else -> "$count albums" })
    }
    AlbumGrid(session, albums)
}

private fun tags(values: List<String>): List<String?> =
    listOf(null) + values.filter(String::isNotBlank).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

@Composable
private fun AlbumGrid(session: Session, albums: List<Album>) {
    LazyVerticalGrid(GridCells.Adaptive(146.dp), contentPadding = PaddingValues(18.dp, 6.dp, 18.dp, 18.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        items(albums, key = { it.id }) { album ->
            Column(Modifier.clickable { session.show(Page.Record(album)) }) {
                Art(session, album.cover, Modifier.fillMaxWidth().aspectRatio(1f))
                Spacer(Modifier.height(8.dp))
                TitleLine(album.name)
                Caption(listOfNotNull(album.artist.ifBlank { null }, album.year?.toString()).joinToString(" · "))
            }
        }
    }
}

@Composable
internal fun Details(session: Session, page: Page) {
    var rows by remember(page) { mutableStateOf(MusicList()) }
    var failure by remember(page) { mutableStateOf<String?>(null) }
    var loading by remember(page) { mutableStateOf(true) }
    var reload by remember(page) { mutableIntStateOf(0) }
    LaunchedEffect(page, reload) {
        loading = true
        failure = null
        val file = session.detailFile(page)
        try {
            if (rows.empty) rows = withContext(Dispatchers.IO) { file.readData<MusicList>() ?: MusicList() }
            val fresh = withContext(Dispatchers.IO) { session.fetchDetail(page) }
            rows = fresh
            withContext(Dispatchers.IO) { file.saveData(fresh) }
        } catch (e: IOException) { failure = e.displayMessage() }
        finally { loading = false }
    }
    val name = when (page) {
        is Page.Record -> page.item.name
        is Page.Performer -> page.item.name
        is Page.Mix -> page.item.name
        else -> return
    }
    Column {
        Header(name, session::back) {
            when (page) {
                is Page.Performer -> Star(session.catalog.favorites.artists.any { it.id == page.item.id }) { session.star(page.item) }
                is Page.Record -> Star(session.catalog.favorites.albums.any { it.id == page.item.id }) { session.star(page.item) }
                else -> Unit
            }
            Action(Icons.Rounded.Refresh, "Refresh", !loading) { reload++ }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        failure?.let { Status(it) { reload++ } }
        if (!loading && rows.empty && failure == null) Status("Nothing here yet.")
        if (page is Page.Performer) {
            AlbumGrid(session, rows.albums)
        } else {
            val songs = rows.songs
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 760.dp
                Row {
                    if (wide) Column(Modifier.width(340.dp).verticalScroll(rememberScrollState())) {
                        ReleaseInfo(session, page, songs)
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        if (!wide) item { ReleaseInfo(session, page, songs) }
                        songRows(session, songs, page is Page.Record)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseInfo(session: Session, page: Page, songs: List<Song>) {
    val album = (page as? Page.Record)?.item
    val mix = (page as? Page.Mix)?.item
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Art(session, album?.cover ?: mix?.cover, Modifier.widthIn(max = 300.dp).fillMaxWidth().aspectRatio(1f))
        Text(album?.name ?: mix!!.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (album != null) {
            ArtistLink(session, album.artistId, album.artist)
            Caption((album.genres + listOfNotNull(album.year?.toString())).joinToString(" · "))
        }
        if (!mix?.comment.isNullOrBlank()) Text(mix!!.comment)
        if (songs.isNotEmpty()) {
            Caption(summary(songs.size, songs.sumOf { it.seconds }))
            PlayActions(session, songs, album != null)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (session.downloads.enabled) {
                    val saved = songs.all { session.downloads.saved(it.id) }
                    val pending = songs.any { session.downloads.queued(it.id) }
                    TextButton({ session.downloads.enqueue(songs) }, enabled = !pending && !saved && !session.downloads.deleting) {
                        Icon(if (saved) Icons.Rounded.DownloadDone else Icons.Rounded.Download, null)
                        Text(when { saved -> "Downloaded"; pending -> "Downloading"; else -> "Download" })
                    }
                }
                TextButton({ session.audio.enqueue(songs, false) }) { Text("Add to queue") }
            }
            TransferStatus(session.downloads)
        }
    }
}

@Composable
internal fun ArtistLink(session: Session, id: String?, name: String) {
    if (id == null) Text(name)
    else TextButton({
        session.show(Page.Performer(session.catalog.artists.find { it.id == id } ?: Artist(id, name, null, null)))
    }) { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

internal fun summary(count: Int, duration: Int) =
    (if (count == 1) "1 song" else "$count songs") + " · " + clock(duration)

internal fun clock(seconds: Int): String {
    val hours = seconds / 3600
    val mins = (seconds / 60 % 60).toString()
    val secs = (seconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:" + mins.padStart(2, '0') + ":" + secs else "$mins:$secs"
}

@Composable
internal fun Star(selected: Boolean, click: () -> Unit) {
    Action(if (selected) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        if (selected) "Remove from favorites" else "Add to favorites", active = selected, click = click)
}

@Composable
internal fun PlayActions(session: Session, songs: List<Song>, album: Boolean = false) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        Button({ session.audio.play(songs) }) {
            Icon(Icons.Rounded.PlayArrow, null)
            Text(if (album) "Play album" else "Play all")
        }
        FilledTonalButton({ session.audio.play(songs, shuffle = true) }) {
            Icon(Icons.Rounded.Shuffle, null)
            Text("Shuffle")
        }
    }
}

internal fun LazyListScope.songRows(session: Session, songs: List<Song>, album: Boolean = false, single: Boolean = false) {
    val order = if (album) songs.indices.sortedBy { songs[it].disc } else songs.indices.toList()
    val discs = album && order.isNotEmpty() && songs[order.first()].disc != songs[order.last()].disc
    itemsIndexed(order) { position, i ->
        val song = songs[i]
        if (discs && (position == 0 || songs[order[position - 1]].disc != song.disc)) GroupTitle("Disc " + song.disc)
        ListItem({ TitleLine(song.title, session.audio.now?.id == song.id) },
            Modifier.clickable { if (single) session.audio.play(listOf(song)) else session.audio.play(songs, i) },
            supportingContent = { Caption(song.artist) },
            leadingContent = {
                if (album) Text((song.track ?: (i + 1)).toString())
                else Art(session, song.cover, Modifier.size(48.dp))
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (session.downloads.saved(song.id)) Icon(Icons.Rounded.DownloadDone, "Downloaded", Modifier.size(16.dp))
                    Caption(clock(song.seconds))
                    SongMenu(session, song)
                }
            })
    }
}

@Composable
internal fun SongMenu(session: Session, song: Song) {
    var open by remember(song) { mutableStateOf(false) }
    val downloads = session.downloads
    Box {
        Action(Icons.Rounded.MoreVert, "Actions for " + song.title) { open = true }
        DropdownMenu(open, { open = false }) {
            val favorite = session.catalog.favorites.songs.any { it.id == song.id }
            DropdownMenuItem({ Text(if (favorite) "Remove from favorites" else "Add to favorites") },
                { session.star(song); open = false })
            DropdownMenuItem({ Text("Play next") }, { session.audio.enqueue(listOf(song), true); open = false })
            DropdownMenuItem({ Text("Add to queue") }, { session.audio.enqueue(listOf(song), false); open = false })
            if (downloads.enabled && !downloads.saved(song.id)) {
                val waiting = downloads.queued(song.id)
                DropdownMenuItem({ Text(if (waiting) "Queued" else "Download song") },
                    { downloads.enqueue(listOf(song)); open = false }, enabled = !waiting && !downloads.deleting)
            }
        }
    }
}
