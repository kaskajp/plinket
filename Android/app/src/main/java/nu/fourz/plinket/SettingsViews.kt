package nu.fourz.plinket

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.IOException

import android.text.format.Formatter
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource

@Composable
internal fun TransferStatus(d: Downloads) {
    d.error?.let { Status(it) }
    if (d.waiting) Status("Waiting for an allowed network.")
    else if (d.pending > 0) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Status("Downloading · " + d.pending + " remaining")
    }
}

@Composable
internal fun DownloadList(session: Session) {
    val downloads = session.downloads
    val songs = downloads.completed.map { it.song }
    TransferStatus(downloads)
    if (songs.isEmpty()) Status("Download an album or use a song’s menu to keep music for offline playback.")
    else LazyColumn {
        item { PlayActions(session, songs) }
        songRows(session, songs)
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    ListItem({ Text(label) }, trailingContent = { Switch(checked, change) })
}

@Composable
private fun PairingCode(code: String) {
    val context = LocalContext.current
    FlowRow(
        modifier = Modifier.padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(code, Modifier.align(Alignment.CenterVertically),
            style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
        FilledTonalButton(onClick = {
            val clip = ClipData.newPlainText("Plinket pairing code", code)
            clip.description.extras = PersistableBundle().apply {
                // ClipDescription.EXTRA_IS_SENSITIVE is only exposed from API 33.
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
        }) {
            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Copy code")
        }
    }
}

@Composable
internal fun Settings(session: Session) {
    val downloads = session.downloads
    var confirm by remember { mutableStateOf(false) }
    val formats = mapOf("original" to "Original", "opus" to "Opus", "mp3" to "MP3")
    fun size(bytes: Long) = Formatter.formatFileSize(session.app, bytes)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        GroupTitle("Server")
        ListItem({ Text(session.client.user) }, supportingContent = { Text(session.client.base.toString()) },
            trailingContent = { TextButton(session.app.music::signOut) { Text("Sign out") } })
        HorizontalDivider()
        GroupTitle("Assistants")
        val assistant = session.assistant
        ListItem({ Text("ChatGPT") }, supportingContent = { Text(assistant.status) },
            trailingContent = {
                if (assistant.enabled) TextButton(assistant::disconnect) { Text("Disconnect") }
                else TextButton(assistant::pair) { Text("Pair player") }
            })
        assistant.code?.let { PairingCode(it) }
        Status("Connect https://plinketmcp.4z.nu/mcp in ChatGPT. A paired assistant can search your library, read your queue and control playback through Plinket’s relay while the app is running. Keep pairing codes out of chat.")
        HorizontalDivider()
        GroupTitle("Downloads")
        Toggle("Enable downloads", downloads.enabled, downloads::enable)
        ListItem({ Text("Download format") }, trailingContent = {
            Choice(formats.getValue(downloads.format), formats.keys.toList(), downloads.format, formats::getValue, downloads::chooseFormat)
        })
        Toggle("Allow downloads on cellular and metered networks", downloads.cellular, downloads::allowCellular)
        ListItem({ Text("Max storage") }, trailingContent = {
            Choice(downloads.limit.toString() + " GB", listOf(1, 5, 10, 20, 50), downloads.limit, { "$it GB" }, downloads::storage)
        })
        Status("Format changes apply to new downloads. Opus and MP3 require server support. Transfers pause when you leave Plinket. Disabling downloads keeps saved songs.")
        TransferStatus(downloads)
        ListItem({ Text("Download storage") }, supportingContent = {
            val counts = remember(downloads.completed) {
                val songs = downloads.completed.map { it.song }
                val albums = songs.map { it.albumId ?: it.album }.filter(String::isNotBlank).distinct().size
                val artists = songs.map { it.artistId ?: it.artist }.filter(String::isNotBlank).distinct().size
                songs.size.toString() + " songs · $albums albums · $artists artists"
            }
            Text(counts + "\n" + size(downloads.used) + " used · " + size(downloads.free) + " free on device")
        })
        TextButton({ confirm = true }, enabled = !downloads.deleting && (downloads.pending > 0 || downloads.completed.isNotEmpty())) {
            Text("Delete all downloads")
        }
        HorizontalDivider()
        ListItem({ TitleLine("About Plinket") }, Modifier.clickable { session.show(Page.About) },
            supportingContent = { Caption(version) }, trailingContent = { Icon(Icons.Rounded.ChevronRight, null) })
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("Delete all downloads?") },
        text = { Text("Pending downloads will be cancelled and saved songs removed from this device. Your music on the server will be kept.") },
        confirmButton = { TextButton({ confirm = false; downloads.deleteAll() }) { Text("Delete") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}

internal const val version = "Version " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"

@Composable
internal fun About(session: Session) {
    val handler = LocalUriHandler.current
    Column {
        Header("About Plinket", session::back)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(painterResource(R.drawable.plinket), null, Modifier.size(100.dp).clip(RoundedCornerShape(22.dp)))
            Text("Plinket", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Caption(version)
            Text("A music player for your Navidrome library, made for intentional, album-first listening.")
            Text("Plinket is an independently developed, unofficial client for Navidrome. It is not affiliated with or endorsed by the Navidrome project or its developers.")
            TextButton({ handler.openUri("https://plinket.4z.nu") }) { Text("Visit website") }
            TextButton({ handler.openUri("https://plinket.4z.nu/privacy/") }) { Text("Privacy policy") }
            TextButton({ session.show(Page.Notes) }) { Text("What’s new") }
            OutlinedButton({ session.show(Page.Report) }) { Text("Report a problem") }
        }
    }
}

@Composable
internal fun Notes(session: Session) {
    val notes by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { session.app.assets.open("CHANGELOG.md").bufferedReader().use { it.readLines() } }
    }
    Column {
        Header("What’s new", session::back)
        LazyColumn(contentPadding = PaddingValues(20.dp)) {
            items(notes) { line ->
                when {
                    line.startsWith("## ") -> GroupTitle(line.drop(3))
                    line.startsWith("- ") -> Text("•  " + line.drop(2), Modifier.padding(vertical = 5.dp))
                }
            }
        }
    }
}
