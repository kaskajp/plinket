package nu.fourz.plinket

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import coil.ImageLoader
import coil.disk.DiskCache
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException

class Plinket : Application() {
    internal val http = musicHttpClient()
    internal val music by lazy { MusicModel(this) }
    internal val audio by lazy { Audio(this) }
}

internal class MusicModel(private val app: Plinket) {
    private val account = Account(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val ready = CompletableDeferred<Unit>()
    var session by mutableStateOf<Session?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var restoring by mutableStateOf(true)
        private set
    var foreground = false
        set(value) {
            field = value
            session?.downloads?.foreground(value)
            if (!value) app.audio.save()
        }

    init {
        login {
            val saved = withContext(Dispatchers.IO) { account.read() }
            if (saved != null) open(saved)
        }
    }

    private fun login(work: suspend () -> Unit) {
        if (loading) return
        loading = true
        loadError = null
        scope.launch {
            try { work() }
            catch (e: IOException) { loadError = e.displayMessage() }
            catch (_: GeneralSecurityException) { loadError = "Couldn’t open the protected login. Sign in again." }
            catch (_: SerializationException) { loadError = "Couldn’t restore your login. Sign in again." }
            finally {
                loading = false
                restoring = false
                ready.complete(Unit)
            }
        }
    }

    fun connect(address: String, username: String, password: String) = login {
        val base = serverUrl(address)
        val credentials = Login(base.toString(), username.trim(), password)
        withContext(Dispatchers.IO) {
            Subsonic(app.http, base, credentials.user, password).ping()
            account.save(credentials)
        }
        open(credentials)
    }

    private suspend fun open(login: Login) {
        val current = Session(app, login)
        try {
            current.load()
            app.audio.attach(current)
            session = current
            current.assistant.restore()
            current.downloads.foreground(foreground)
            current.refresh()
        } catch (e: IOException) {
            current.close()
            throw e
        }
    }

    fun signOut() {
        val previous = session ?: return
        account.clear()
        app.audio.detach()
        previous.close()
        session = null
        login {
            previous.scope.coroutineContext.job.join()
            withContext(Dispatchers.IO) {
                if (!previous.cache.deleteRecursively()) throw ServerError("Signed out. Couldn’t clear all cached library data.")
            }
        }
    }
}

internal enum class Section { Albums, Artists, Playlists, Favorites, Downloads, Search, Settings }

internal sealed interface Page {
    data class Record(val item: Album) : Page
    data class Performer(val item: Artist) : Page
    data class Mix(val item: Playlist) : Page
    data object Playing : Page
    data object Queue : Page
    data object About : Page
    data object Notes : Page
    data object Report : Page
}

internal class Session(val app: Plinket, login: Login) {
    var draft = Draft()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val client = Subsonic(app.http, serverUrl(login.address), login.user, login.password)
    private val home = File(app.noBackupFilesDir, login.key)
    val cache = File(home, "library")
    val assistant = AssistantConnection(this, ProtectedFile(File(home, "assistant"), "PlinketAssistant"))
    private val catalogFile = File(cache, "catalog.json")
    val downloads = Downloads(this, File(home, "downloads"))
    val images = ImageLoader.Builder(app).okHttpClient(app.http).respectCacheHeaders(false)
        .diskCache { DiskCache.Builder().directory(File(cache, "covers")).maxSizeBytes(180_000_000L).build() }.build()
    val audio get() = app.audio
    val preferences = app.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val paths = Section.entries.associateWith { mutableStateListOf<Page>() }
    var section by mutableStateOf(Section.Albums)
    val path get() = paths.getValue(section)
    val page get() = path.lastOrNull()
    fun back() { path.removeLastOrNull() }
    fun show(page: Page) { path.add(page) }
    fun switch(to: Section) {
        if (section == to) path.clear()
        section = to
    }

    var catalog by mutableStateOf(Catalog())
        private set
    private val pending = mutableStateMapOf<Section, Job>()
    fun busy(section: Section) = section in pending
    suspend fun awaitRefresh(section: Section) { pending[section]?.join() }
    var errors = mutableStateMapOf<Section, String>()
    var message by mutableStateOf<String?>(null)
    private val changes = Mutex()

    suspend fun load() {
        catalog = withContext(Dispatchers.IO) {
            cache.mkdirs()
            catalogFile.readData<Catalog>() ?: Catalog()
        }
        downloads.open()
    }

    fun refresh(only: Section? = null) {
        for (target in listOf(Section.Albums, Section.Artists, Section.Playlists, Section.Favorites)) {
            if (only != null && target != only || busy(target)) continue
            errors.remove(target)
            val work = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (target == Section.Favorites) {
                        changes.withLock { update(withContext(Dispatchers.IO) { fetch(target) }) }
                    } else {
                        val change = withContext(Dispatchers.IO) { fetch(target) }
                        changes.withLock { update(change) }
                    }
                } catch (e: IOException) { errors[target] = e.displayMessage() }
                finally { pending.remove(target) }
            }
            pending[target] = work
            work.start()
        }
    }

    private suspend fun update(change: (Catalog) -> Catalog) {
        catalog = change(catalog)
        store()
    }

    private fun fetch(target: Section): (Catalog) -> Catalog = when (target) {
        Section.Albums -> client.allAlbums().let { rows -> { it.copy(albums = rows) } }
        Section.Artists -> client.artists().let { rows -> { it.copy(artists = rows) } }
        Section.Playlists -> client.playlists().let { rows -> { it.copy(playlists = rows) } }
        Section.Favorites -> client.favorites().let { rows -> { it.copy(favorites = rows) } }
        else -> error("No server collection")
    }

    private suspend fun store() {
        val snapshot = catalog
        withContext(Dispatchers.IO) { catalogFile.saveData(snapshot) }
    }

    fun star(item: Favorite) {
        scope.launch {
            changes.withLock {
                val list = catalog.favorites
                val key: String
                val id: String
                val result: MusicList
                val add: Boolean
                when (item) {
                    is Album -> {
                        key = "albumId"; id = item.id
                        add = list.albums.none { it.id == id }
                        result = list.copy(albums = if (add) list.albums + item else list.albums.filterNot { it.id == id })
                    }
                    is Artist -> {
                        key = "artistId"; id = item.id
                        add = list.artists.none { it.id == id }
                        result = list.copy(artists = if (add) list.artists + item else list.artists.filterNot { it.id == id })
                    }
                    is Song -> {
                        key = "id"; id = item.id
                        add = list.songs.none { it.id == id }
                        result = list.copy(songs = if (add) list.songs + item else list.songs.filterNot { it.id == id })
                    }
                }
                catalog = catalog.copy(favorites = result)
                try { withContext(Dispatchers.IO) { client.favorite(key, id, add) } }
                catch (e: IOException) {
                    catalog = catalog.copy(favorites = list)
                    message = e.displayMessage()
                    return@withLock
                }
                try { store() }
                catch (_: IOException) { message = "Couldn’t cache favorites on this device." }
            }
        }
    }

    fun detailFile(page: Page) = File(cache, when (page) {
        is Page.Record -> "album-" + page.item.id.digest()
        is Page.Performer -> "artist-" + page.item.id.digest()
        is Page.Mix -> "playlist-" + page.item.id.digest()
        else -> error("No detail")
    })

    fun fetchDetail(page: Page): MusicList = when (page) {
        is Page.Record -> MusicList(songs = client.tracks(page.item))
        is Page.Performer -> MusicList(albums = client.discography(page.item.id))
        is Page.Mix -> MusicList(songs = client.entries(page.item.id))
        else -> error("No detail")
    }

    fun close() {
        assistant.disconnect()
        downloads.close()
        images.shutdown()
        scope.cancel()
    }
}

internal fun IOException.displayMessage(): String = when (this) {
    is ServerError -> message.orEmpty()
    is javax.net.ssl.SSLException -> "Couldn’t verify the secure connection. Check the server address and certificate."
    else -> "Couldn’t reach the music server. Check your connection and try again."
}
