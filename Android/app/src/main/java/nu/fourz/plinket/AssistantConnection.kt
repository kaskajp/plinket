package nu.fourz.plinket

import androidx.compose.runtime.*
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.*

internal class AssistantConnection(private val session: Session, private val store: ProtectedFile) {
    private val http = session.app.http.newBuilder().pingInterval(25, TimeUnit.SECONDS).build()
    private var worker: Job? = null
    private var socket: WebSocket? = null
    private var hasCredential = false
    var code by mutableStateOf<String?>(null)
        private set
    var enabled by mutableStateOf(false)
        private set
    var status by mutableStateOf("Not connected")
        private set

    fun restore() {
        session.scope.launch {
            val token = try { withContext(Dispatchers.IO) { store.read() } }
            catch (_: IOException) { status = "Couldn’t read the saved connection."; return@launch }
            catch (_: GeneralSecurityException) { status = "Couldn’t unlock the saved connection."; return@launch }
            if (token != null && !enabled) start(token, true)
        }
    }

    fun pair() {
        if (!enabled) start(UUID.randomUUID().toString() + UUID.randomUUID(), false)
    }

    fun disconnect() {
        socket?.send("""{"type":"disconnect"}""")
        worker?.cancel()
        worker = null
        store.clear()
        code = null
        enabled = false
        hasCredential = false
        status = "Not connected"
    }

    private fun start(token: String, saved: Boolean) {
        enabled = true
        hasCredential = saved
        status = "Connecting…"
        worker = session.scope.launch {
            var backoff = 1000L
            while (isActive) {
                try { listen(token) }
                catch (_: IOException) { status = "Connection interrupted." }
                catch (_: GeneralSecurityException) { status = "Couldn’t protect this connection." }
                catch (_: SerializationException) { status = "Unexpected relay response." }
                ensureActive()
                if (!hasCredential) {
                    disconnect()
                    status = "Connection ended. Pair again to reconnect."
                    return@launch
                }
                if (status.startsWith("Connected")) backoff = 1000L
                code = null
                status = "Reconnecting…"
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private suspend fun listen(token: String) {
        val hello = buildJsonObject {
            put("platform", "Android")
            put("token", token)
            put("pair", !hasCredential)
        }.toString()
        val player = AssistantPlayer(session.audio, session.client)
        var connected = false
        callbackFlow {
            val request = Request.Builder().url("wss://plinketmcp.4z.nu/player").build()
            val connection = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(hello) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.length > 8192 || !trySend(text).isSuccess) close()
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { close() }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close() }
            })
            socket = connection
            awaitClose {
                connection.close(1000, null)
                if (socket === connection) socket = null
            }
        }.collect { text ->
            currentCoroutineContext().ensureActive()
            val message = Json.decodeFromString<PlayerMessage>(text)
            when (message.type) {
                "code" -> {
                    if (connected) throw IOException("Already connected")
                    if (!hasCredential) store.save(token)
                    hasCredential = true
                    code = message.code
                    status = "Enter this code on the Plinket consent page within five minutes."
                }
                "connected" -> {
                    if (!hasCredential) throw IOException("Missing player credential")
                    connected = true
                    code = null
                    status = "Connected · Android " + message.tag.orEmpty()
                }
                "revoked" -> disconnect()
                "command" -> {
                    if (!connected) throw IOException("Unpaired")
                    val result = try { player.execute(message) } catch (_: IOException) { null }
                    currentCoroutineContext().ensureActive()
                    socket?.send(buildJsonObject {
                        put("id", message.id)
                        if (result != null) put("result", result) else put("error", "unavailable")
                    }.toString())
                }
                else -> throw IOException("Unexpected relay response")
            }
        }
    }
}
