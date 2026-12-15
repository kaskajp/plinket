package nu.fourz.plinket

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.content.ComponentName
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private val music get() = (application as Plinket).music
    private val controller by lazy {
        MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller
        setContent {
            val scheme = if (isSystemInDarkTheme()) {
                darkColorScheme(primary = Color(0xFFD8B6FF), background = Color(0xFF16111D), surface = Color(0xFF16111D))
            } else {
                lightColorScheme(primary = Color(0xFF7941BD), background = Color(0xFFFCFAFF), surface = Color(0xFFFCFAFF))
            }
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize()) {
                    val session = music.session
                    when {
                        music.restoring -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Brand() }
                        session == null -> SignIn(music.loading, music.loadError, music::connect)
                        else -> Library(session)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        music.foreground = true
    }

    override fun onDestroy() {
        MediaController.releaseFuture(controller)
        super.onDestroy()
    }

    override fun onStop() {
        if (!isChangingConfigurations) music.foreground = false
        super.onStop()
    }
}

@Composable
private fun SignIn(loading: Boolean, error: String?, connect: (String, String, String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val gradient = Brush.linearGradient(listOf(colors.primary.copy(alpha = 0.12f), Color.Transparent))
    BoxWithConstraints(
        Modifier.fillMaxSize().background(gradient).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        val wide = maxWidth >= 800.dp
        val content = Modifier.widthIn(max = 1000.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp)
        if (wide) {
            Row(content, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                Brand()
                Credentials(loading, error, connect)
            }
        } else {
            Column(content, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(26.dp)) {
                Brand()
                Credentials(loading, error, connect)
            }
        }
    }
}

@Composable
private fun Brand() {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.plinket), null, Modifier.size(100.dp).clip(RoundedCornerShape(24.dp)))
        Spacer(Modifier.height(14.dp))
        Text("Plinket", fontSize = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Text("Your music, album by album.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Credentials(loading: Boolean, error: String?, connect: (String, String, String) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val ready = !loading && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
    val submit = { if (ready) connect(address, username, password) }
    Column(Modifier.widthIn(max = 392.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Connect to your library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Sign in to your Navidrome or Subsonic server.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            address, { address = it }, Modifier.fillMaxWidth().testTag("server"), enabled = !loading,
            label = { Text("Server address") }, placeholder = { Text("https://music.example.com") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next), singleLine = true,
        )
        OutlinedTextField(
            username, { username = it }, Modifier.fillMaxWidth().testTag("username"), enabled = !loading,
            label = { Text("Username") }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth().testTag("password"), enabled = !loading,
            label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
        Button(submit, Modifier.fillMaxWidth().height(52.dp), enabled = ready) {
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Text("Sign in", style = MaterialTheme.typography.titleMedium)
        }
    }
}
