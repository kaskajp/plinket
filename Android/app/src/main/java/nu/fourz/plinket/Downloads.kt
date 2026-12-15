package nu.fourz.plinket

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException

@Serializable
internal data class Copy(val song: Song, val format: String, val size: Long)

internal class Downloads(private val session: Session, private val directory: File) {
    private val network = session.app.getSystemService(ConnectivityManager::class.java)
    private val prefs = session.app.getSharedPreferences("transfers", Context.MODE_PRIVATE)
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    var cellular by mutableStateOf(prefs.getBoolean("cellular", false))
        private set
    var format by mutableStateOf(prefs.getString("format", "original")!!)
        private set
    var limit by mutableIntStateOf(prefs.getInt("limit", 5))
        private set
    var completed by mutableStateOf<List<Copy>>(emptyList())
        private set
    val used get() = completed.sumOf { it.size }
    val free get() = directory.usableSpace
    private val tasks = mutableStateListOf<Pair<Song, String>>()
    val pending get() = tasks.size
    var waiting by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var deleting by mutableStateOf(false)
        private set
    private var foreground = false
    private var worker: Job? = null
    private var call: Call? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
        fun changed() { session.scope.launch { checkNetwork() } }
    }

    fun file(id: String) = File(directory, id.digest() + ".audio")
    private fun record(id: String) = File(directory, id.digest() + ".json")
    fun queued(id: String) = tasks.any { it.first.id == id }
    fun saved(id: String) = completed.any { it.song.id == id }

    suspend fun open() {
        completed = withContext(Dispatchers.IO) {
            directory.mkdirs()
            val files = directory.listFiles().orEmpty()
            files.filter { it.extension == "part" }.forEach { it.delete() }
            files.filter { it.extension == "json" }.sortedBy { it.lastModified() }
                .mapNotNull { it.readData<Copy>() }.filter { file(it.song.id).length() == it.size && it.size > 0 }
        }
        network.registerDefaultNetworkCallback(callback)
        registered = true
    }

    private var registered = false
    fun close() {
        if (registered) network.unregisterNetworkCallback(callback)
        cancelPending()
    }

    fun foreground(active: Boolean) {
        foreground = active
        checkNetwork()
    }

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
        if (!enabled) cancelPending()
    }

    fun allowCellular(value: Boolean) {
        cellular = value
        prefs.edit().putBoolean("cellular", value).apply()
        checkNetwork()
    }

    fun chooseFormat(value: String) {
        format = value
        prefs.edit().putString("format", value).apply()
    }

    fun storage(gb: Int) {
        if (gb * 1_000_000_000L < used) {
            error = "Delete downloads before lowering the limit below current usage."
            return
        }
        limit = gb
        prefs.edit().putInt("limit", gb).apply()
    }

    fun enqueue(songs: List<Song>) {
        if (!enabled || deleting) return
        val known = (completed.map { it.song.id } + tasks.map { it.first.id }).toMutableSet()
        songs.filter { known.add(it.id) }.forEach { tasks.add(it to format) }
        error = null
        checkNetwork()
    }

    private fun allowed() = foreground && network.activeNetwork != null && (cellular || !network.isActiveNetworkMetered)

    private fun checkNetwork() {
        waiting = pending > 0 && !allowed()
        if (waiting) call?.cancel()
        if (waiting || pending == 0 || worker?.isCompleted == false || deleting) return
        worker = session.scope.launch {
            while (isActive && tasks.isNotEmpty() && allowed()) {
                val (song, encoding) = tasks.first()
                val request = Request.Builder().url(session.client.download(song.id, encoding)).build()
                val requestCall = session.app.http.newCall(request)
                call = requestCall
                try {
                    val budget = limit * 1_000_000_000L - used
                    val copy = withContext(Dispatchers.IO) { transfer(song, encoding, requestCall, budget) }
                    completed = completed + copy
                } catch (e: IOException) {
                    if (requestCall.isCanceled()) continue
                    error = (e as? ServerError)?.message ?: "Download failed. Check your connection and try again."
                } finally {
                    call = null
                }
                if (tasks.firstOrNull()?.first == song) tasks.removeAt(0)
            }
            waiting = pending > 0
        }
    }

    private fun transfer(song: Song, encoding: String, request: Call, budget: Long): Copy {
        val temp = File(directory, song.id.digest() + ".part")
        try {
            request.execute().use { response ->
                if (!response.isSuccessful) throw ServerError("Download failed (HTTP " + response.code + ").")
                val input = response.body?.byteStream() ?: throw IOException()
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        if (request.isCanceled()) throw IOException()
                        if (size > budget || free < count) throw ServerError("Not enough download storage.")
                        output.write(buffer, 0, count)
                    }
                }
            }
            validate(temp, encoding)
            if (request.isCanceled()) throw IOException()
            if (temp.length() + used > limit * 1_000_000_000L) throw ServerError("Not enough download storage.")
            val copy = Copy(song, encoding, temp.length())
            if (!temp.renameTo(file(song.id))) throw IOException()
            try { record(song.id).saveData(copy) }
            catch (e: IOException) { file(song.id).delete(); throw e }
            return copy
        } finally {
            temp.delete()
        }
    }

    private fun validate(file: File, format: String) {
        val extractor = MediaExtractor()
        val invalid = ServerError("The server did not return playable " + format + " audio. Try another format.")
        try {
            extractor.setDataSource(file.path)
            val playable = (0 until extractor.trackCount).map(extractor::getTrackFormat).any {
                val mime = it.getString(MediaFormat.KEY_MIME) ?: return@any false
                val matches = when (format) {
                    "opus" -> mime == "audio/opus"
                    "mp3" -> mime == "audio/mpeg"
                    else -> mime.startsWith("audio/")
                }
                matches && (mime == "audio/raw" || MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(it) != null)
            }
            if (!playable) throw invalid
        } catch (_: IOException) { throw invalid }
        catch (_: RuntimeException) { throw invalid }
        finally { extractor.release() }
    }

    private fun cancelPending() {
        call?.cancel()
        tasks.clear()
        waiting = false
    }

    fun deleteAll() {
        if (deleting) return
        deleting = true
        cancelPending()
        session.scope.launch {
            worker?.join()
            val remaining = withContext(Dispatchers.IO) {
                completed.filter {
                    if (file(it.song.id).exists() && !file(it.song.id).delete()) true
                    else { record(it.song.id).delete(); false }
                }
            }
            completed = remaining
            error = if (remaining.isEmpty()) null else "Some downloads could not be deleted."
            deleting = false
        }
    }
}
