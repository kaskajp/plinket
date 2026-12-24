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

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalUriHandler
import coil.compose.AsyncImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString

@Serializable
internal class ProblemReport(
    val id: String, val title: String, val details: String, val screenshots: List<String>,
    val platform: String, val osVersion: String, val appVersion: String, val locale: String,
)

internal fun submitReport(http: OkHttpClient, report: ProblemReport, endpoint: String = "https://plinketreport.4z.nu/report") {
    val body = Json.encodeToString(report).toRequestBody("application/json".toMediaType())
    val request = Request.Builder().url(endpoint).post(body).build()
    http.newBuilder().retryOnConnectionFailure(false).readTimeout(90, TimeUnit.SECONDS).build()
        .newCall(request).execute().use { response ->
            if (response.code == 429) throw ServerError("Too many reports. Try again later.")
            if (response.code != 201) throw IOException()
            val receipt = try { Json.parseToJsonElement(response.body?.string().orEmpty()) as? JsonObject }
            catch (_: IllegalArgumentException) { null }
            if ((receipt?.get("id") as? JsonPrimitive)?.content != report.id) throw IOException()
        }
}

internal fun screenshot(bytes: ByteArray): ByteArray {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val size = info.size
        val scale = minOf(1.0, 1600.0 / maxOf(size.width, size.height))
        decoder.setTargetSize((size.width * scale).toInt().coerceAtLeast(1), (size.height * scale).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    try {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 82, output) || output.size() > 2 * 1024 * 1024) throw IOException()
        return output.toByteArray()
    } finally { bitmap.recycle() }
}

private fun readImage(resolver: ContentResolver, uri: Uri): ByteArray {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException()
    val data = ByteArrayOutputStream()
    resolver.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (data.size() + count > 20 * 1024 * 1024) throw ServerError("Choose images smaller than 20 MB.")
            data.write(buffer, 0, count)
        }
    } ?: throw IOException()
    return screenshot(data.toByteArray())
}

internal class Draft {
    var title by mutableStateOf("")
    var details by mutableStateOf("")
    var images by mutableStateOf<List<ByteArray>>(emptyList())
    var busy by mutableStateOf(false)
    var sent by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var id = UUID.randomUUID().toString()
    val empty get() = title.isEmpty() && details.isEmpty() && images.isEmpty()

    fun edit() {
        error = null
        id = UUID.randomUUID().toString()
    }

    fun attach(session: Session, uris: List<Uri>) {
        if (uris.isEmpty() || busy) return
        if (images.size + uris.size > 3) {
            error = "Attach up to three screenshots."
            return
        }
        busy = true
        session.scope.launch {
            val message = "Couldn’t open this image. Choose a different screenshot."
            try {
                images = images + withContext(Dispatchers.IO) { uris.map { readImage(session.app.contentResolver, it) } }
                edit()
            } catch (e: IOException) { error = (e as? ServerError)?.message ?: message }
            catch (_: SecurityException) { error = message }
            catch (_: IllegalArgumentException) { error = message }
            finally { busy = false }
        }
    }

    fun send(session: Session) {
        if (busy || sent) return
        busy = true
        error = null
        session.scope.launch {
            try {
                val locale = Locale.getDefault().toLanguageTag()
                val report = ProblemReport(id, title.trim(), details.trim(), images.map { it.toByteString().base64() },
                    "Android", Build.VERSION.RELEASE, version, locale)
                withContext(Dispatchers.IO) { submitReport(session.app.http, report) }
                sent = true
            } catch (e: IOException) { error = (e as? ServerError)?.message ?: "Couldn’t send the report. Try again." }
            finally { busy = false }
        }
    }
}

@Composable
internal fun Report(session: Session) {
    val draft = session.draft
    val links = LocalUriHandler.current
    var discard by remember { mutableStateOf(false) }
    fun close() {
        session.draft = Draft()
        session.back()
    }
    fun back() {
        if (draft.busy) return
        if (draft.empty || draft.sent) close() else discard = true
    }
    BackHandler { back() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { draft.attach(session, it) }
    Column {
        Header("Report a problem", ::back)
        if (draft.sent) {
            Status("Thank you. Your report was sent to the developer for review.")
            TextButton(::close) { Text("Done") }
            return@Column
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(draft.title, { if (it.length <= 200) { draft.title = it; draft.edit() } },
                Modifier.fillMaxWidth(), label = { Text("Summary") }, enabled = !draft.busy, singleLine = true)
            OutlinedTextField(draft.details, { if (it.length <= 10000) { draft.details = it; draft.edit() } },
                Modifier.fillMaxWidth(), label = { Text("What happened?") }, enabled = !draft.busy, minLines = 5)
            Text("Attach up to three optional screenshots. Check them for private information before sending.")
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                draft.images.forEachIndexed { index, image ->
                    AsyncImage(image, "Screenshot", Modifier.size(100.dp))
                    Action(Icons.Rounded.Close, "Remove screenshot", !draft.busy) {
                        draft.images = draft.images.filterIndexed { i, _ -> i != index }
                        draft.edit()
                    }
                }
            }
            OutlinedButton({ picker.launch(arrayOf("image/*")) }, enabled = !draft.busy && draft.images.size < 3) { Text("Choose screenshots") }
            Text("Your report, chosen screenshots, app version, Android version and language go to the developer’s private GitHub inbox. Plinket excludes your server address, password and listening history unless you include them yourself.")
            TextButton({ links.openUri("https://plinket.4z.nu/privacy/") }) { Text("Privacy policy") }
            draft.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (draft.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button({ draft.send(session) }, enabled = !draft.busy && draft.title.isNotBlank() && draft.details.isNotBlank()) { Text("Send report") }
        }
    }
    if (discard) AlertDialog({ discard = false }, title = { Text("Discard this report?") },
        confirmButton = { TextButton(::close) { Text("Discard report") } },
        dismissButton = { TextButton({ discard = false }) { Text("Keep editing") } })
}
