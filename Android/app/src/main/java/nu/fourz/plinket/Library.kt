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

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.res.painterResource
import coil.compose.AsyncImage

private val Section.icon get() = when (this) {
    Section.Albums -> Icons.Rounded.Album
    Section.Artists -> Icons.Rounded.People
    Section.Playlists -> Icons.Rounded.LibraryMusic
    Section.Favorites -> Icons.Rounded.Favorite
    Section.Downloads -> Icons.Rounded.Download
    Section.Search -> Icons.Rounded.Search
    Section.Settings -> Icons.Rounded.Settings
}

@Composable
internal fun Library(session: Session) {
    val page = session.page
    val snacks = remember { SnackbarHostState() }
    val message = session.message
    LaunchedEffect(message) {
        if (message != null) {
            snacks.showSnackbar(message)
            session.message = null
        }
    }
    BackHandler(page != null) { session.back() }
    val state = rememberSaveableStateHolder()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        val wide = maxWidth >= 740.dp
        Row {
            if (wide && page != Page.Report) {
                NavigationRail(Modifier.verticalScroll(rememberScrollState())) {
                    Image(painterResource(R.drawable.plinket), null, Modifier.padding(vertical = 14.dp)
                        .size(44.dp).clip(RoundedCornerShape(10.dp)))
                    Section.entries.forEach { tab ->
                        NavigationRailItem(session.section == tab, { session.switch(tab) },
                            icon = { Icon(tab.icon, null) }, label = { Text(tab.name) })
                    }
                }
                VerticalDivider()
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val key = session.section.name + "/" + session.path.size
                    state.SaveableStateProvider(key) {
                        when (page) {
                            is Page.Record, is Page.Performer, is Page.Mix -> Details(session, page)
                            Page.Playing -> NowPlaying(session)
                            Page.Queue -> Queue(session)
                            Page.About -> About(session)
                            Page.Notes -> Notes(session)
                            Page.Report -> Report(session)
                            null -> Collection(session)
                        }
                    }
                }
                SnackbarHost(snacks, Modifier.align(Alignment.CenterHorizontally))
                if (page != Page.Playing && page != Page.Report) MiniPlayer(session, wide)
                if (!wide && page != Page.Playing && page != Page.Report) {
                    ScrollableTabRow(session.section.ordinal, edgePadding = 0.dp) {
                        Section.entries.forEach { tab ->
                            Tab(session.section == tab, { session.switch(tab) },
                                text = { Text(tab.name) }, icon = { Icon(tab.icon, null) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Header(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) Action(Icons.Rounded.ArrowBackIosNew, "Back", click = back)
        Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
internal fun Action(icon: ImageVector, label: String, enabled: Boolean = true, active: Boolean = false, click: () -> Unit) {
    IconButton(click, enabled = enabled) {
        Icon(icon, label, tint = if (enabled && active) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
}

@Composable
internal fun Art(session: Session, id: String?, modifier: Modifier) {
    val model = remember(session, id) {
        id?.let { session.artwork(it).build() }
    }
    val icon = painterResource(R.drawable.plinket)
    AsyncImage(model, null, session.images, modifier.clip(RoundedCornerShape(10.dp)),
        placeholder = icon, fallback = icon, error = icon, contentScale = ContentScale.Crop)
}

@Composable
internal fun TitleLine(text: String, selected: Boolean = false) {
    Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = if (selected) MaterialTheme.colorScheme.primary else LocalContentColor.current)
}

@Composable
internal fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Status(text: String, retry: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (retry != null) TextButton(retry) { Text("Retry") }
    }
}

@Composable
internal fun <T> Choice(label: String, values: List<T>, selected: T, title: (T) -> String, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected != values.first(), { open = true }, label = { Text(label) },
            trailingIcon = { Icon(Icons.Rounded.ExpandMore, null) })
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 360.dp)) {
            values.forEach { value ->
                DropdownMenuItem({ Text(title(value)) }, { pick(value); open = false },
                    trailingIcon = { if (value == selected) Icon(Icons.Rounded.Check, null) })
            }
        }
    }
}

@Composable
private fun Collection(session: Session) {
    val section = session.section
    val remote = section in listOf(Section.Albums, Section.Artists, Section.Playlists, Section.Favorites)
    val library = session.catalog
    Column {
        Header(section.name) {
            if (remote) Action(Icons.Rounded.Refresh, "Refresh", !session.busy(section)) { session.refresh(section) }
        }
        if (remote && session.busy(section)) LinearProgressIndicator(Modifier.fillMaxWidth())
        session.errors[section]?.let { Status(it) { session.refresh(section) } }
        when (section) {
            Section.Albums -> Albums(session)
            Section.Artists -> {
                if (library.artists.isEmpty() && !session.busy(section)) Status("No artists found.")
                ArtistIndex(session, library.artists)
            }
            Section.Playlists -> {
                if (library.playlists.isEmpty() && !session.busy(section)) Status("No playlists found.")
                LazyColumn {
                    items(library.playlists) { mix ->
                        ListItem({ TitleLine(mix.name) }, Modifier.clickable { session.show(Page.Mix(mix)) },
                            leadingContent = { Art(session, mix.cover, Modifier.size(60.dp)) },
                            supportingContent = { Caption(listOf(mix.comment, summary(mix.count, mix.seconds)).filter(String::isNotBlank).joinToString(" · ")) })
                    }
                }
            }
            Section.Favorites -> Results(session, library.favorites, if (session.busy(section)) "" else "Favorite an artist, album or song to see it here.")
            Section.Search -> Search(session)
            Section.Downloads -> DownloadList(session)
            Section.Settings -> Settings(session)
        }
    }
}

@Composable
internal fun GroupTitle(title: String) {
    Text(title, Modifier.padding(start = 18.dp, top = 14.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold)
}

@Composable
private fun ArtistIndex(session: Session, artists: List<Artist>) {
    val groups = remember(artists) { artists.groupBy { it.letter } }
    val positions = remember(groups) { groups.values.runningFold(0) { count, group -> count + group.size + 1 } }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Row {
        LazyColumn(Modifier.weight(1f), state = scroll) {
            groups.forEach { (letter, group) ->
                item { GroupTitle(letter) }
                items(group) { ArtistRow(session, it) }
            }
        }
        LazyColumn {
            itemsIndexed(groups.keys.toList()) { i, letter ->
                TextButton({ scope.launch { scroll.scrollToItem(positions[i]) } }) { Text(letter) }
            }
        }
    }
}

@Composable
private fun ArtistRow(session: Session, artist: Artist) {
    ListItem({ TitleLine(artist.name) }, Modifier.clickable { session.show(Page.Performer(artist)) },
        leadingContent = { Art(session, artist.cover, Modifier.size(50.dp).clip(RoundedCornerShape(50))) },
        supportingContent = { artist.albums?.let { Caption(if (it == 1) "1 album" else "$it albums") } },
        trailingContent = { Star(session.catalog.favorites.artists.any { it.id == artist.id }) { session.star(artist) } })
}

@Composable
private fun Results(session: Session, list: MusicList, empty: String) {
    if (list.empty && empty.isNotEmpty()) Status(empty)
    LazyColumn {
        val favorites = session.section == Section.Favorites
        if (favorites && list.albums.isNotEmpty()) {
            item { GroupTitle("Albums") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(list.albums) { album ->
                        Column(Modifier.width(140.dp).clickable { session.show(Page.Record(album)) }) {
                            Art(session, album.cover, Modifier.size(140.dp))
                            TitleLine(album.name)
                            Caption(album.artist)
                        }
                    }
                }
            }
        }
        if (list.artists.isNotEmpty()) {
            item { GroupTitle("Artists") }
            items(list.artists) { ArtistRow(session, it) }
        }
        if (!favorites && list.albums.isNotEmpty()) {
            item { GroupTitle("Albums") }
            items(list.albums) { album ->
                ListItem({ TitleLine(album.name) }, Modifier.clickable { session.show(Page.Record(album)) },
                    leadingContent = { Art(session, album.cover, Modifier.size(56.dp)) },
                    supportingContent = { Caption(album.artist) },
                    trailingContent = { Star(session.catalog.favorites.albums.any { it.id == album.id }) { session.star(album) } })
            }
        }
        if (list.songs.isNotEmpty()) {
            item { GroupTitle("Songs") }
            if (favorites) item { PlayActions(session, list.songs) }
            songRows(session, list.songs, single = !favorites)
        }
    }
}

@Composable
private fun Search(session: Session) {
    var query by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val term = query.trim()
    var result by remember(term, attempt) { mutableStateOf<MusicList?>(null) }
    var error by remember(term, attempt) { mutableStateOf<String?>(null) }
    LaunchedEffect(term, attempt) {
        if (term.isEmpty()) return@LaunchedEffect
        delay(300)
        try { result = withContext(Dispatchers.IO) { session.client.search(term) } }
        catch (e: IOException) { error = e.displayMessage() }
    }
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(16.dp), singleLine = true,
        label = { Text("Artists, albums and songs") },
        trailingIcon = { if (query.isNotEmpty()) Action(Icons.Rounded.Clear, "Clear search") { query = "" } })
    if (term.isEmpty()) return
    when {
        error != null -> Status(error!!) { attempt++ }
        result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Results(session, result!!, "No results for “$term”.")
    }
}
