package nu.fourz.plinket

import android.app.ActivityManager
import android.content.ComponentName
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import java.util.concurrent.TimeUnit
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumPlaybackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Plinket
    private val port get() = InstrumentationRegistry.getArguments().getString("samplePort")

    // Uses the repository’s silent sample server, Android audio decoder and a real foreground service.
    @Test fun browsePlayAndDownload() {
        assumeNotNull(port)
        ui.activityRule.scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        ui.waitUntil(15000) { !app.music.restoring }
        if (app.music.session == null) {
            ui.onNodeWithTag("server").performTextInput("http://127.0.0.1:$port")
            ui.onNodeWithTag("username").performTextInput("sample")
            ui.onNodeWithTag("password").performTextInput("sample")
            ui.onNodeWithText("Sign in").performScrollTo().performClick()
        }
        checkSample()
        if (app.music.session!!.section != Section.Albums) tab("Albums")
        waitFor(hasText("Tidal Lights"))
        verifyMediaBrowser()
        tab("Artists")
        waitFor(hasText("Ashgrove")).performClick()
        waitFor(hasContentDescription("Back")).performClick()
        tab("Playlists")
        waitFor(hasText("Morning Coffee")).performClick()
        waitFor(hasText("Play all"))
        tab("Search")
        waitFor(hasSetTextAction()).performTextInput("Tidal Lights")
        waitFor(hasText("Tidal Lights") and hasClickAction() and !hasSetTextAction()).performClick()
        waitFor(hasText("Play album")).performScrollTo().performClick()
        waitFor(hasContentDescription("Pause"))
        checkBackground()
        waitFor(hasContentDescription("Pause")).performClick()
        waitFor(hasContentDescription("Play")).performClick()
        waitFor(hasContentDescription("Pause"))
        assertEquals("Lonely Machines", app.audio.now?.title)
        ui.onNodeWithContentDescription("Next track").performClick()
        ui.waitUntil(5000) { app.audio.now?.title == "Overpass" }
        waitFor(hasContentDescription("Pause")).performClick()
        waitFor(hasContentDescription("Now playing")).performClick()
        waitFor(hasContentDescription("Previous track") and isEnabled())
        waitFor(hasContentDescription("Playback position")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(45000f) }
        ui.waitUntil(5000) { app.audio.position >= 44000 }
        ui.onNodeWithContentDescription("Previous track").performClick()
        ui.waitUntil(5000) { app.audio.position < 1000 }
        assertEquals("Overpass", app.audio.now?.title)
        ui.onNodeWithContentDescription("Playback position").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(45000f) }
        ui.waitUntil(5000) { app.audio.position >= 44000 }
        ui.onNodeWithContentDescription("Shuffle").performClick()
        ui.runOnUiThread { app.audio.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF }
        waitFor(hasContentDescription("Repeat off")).performClick()
        waitFor(hasContentDescription("Repeat all"))
        waitFor(hasText("Queue")).performScrollTo().performClick()
        waitFor(hasText("Up Next"))
        val before = app.audio.order
        ui.onAllNodesWithContentDescription("Move down")[0].performClick()
        ui.waitUntil(5000) { app.audio.order != before }
        ui.onAllNodesWithContentDescription("Remove from queue")[0].performClick()
        ui.waitUntil(5000) { app.audio.songs.size == before.size - 1 }
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        tab("Favorites")
        waitFor(hasText("Tidal Lights") and hasClickAction() and !hasSetTextAction()).performClick()
        val library = app.music.session!!
        val favorite = library.catalog.favorites.songs.any { it.id == "al-tidal-lights-01" }
        fun toggleFavorite(remove: Boolean) {
            waitFor(hasContentDescription("Actions for Lonely Machines")).performClick()
            waitFor(hasText(if (remove) "Remove from favorites" else "Add to favorites")).performClick()
            ui.waitUntil(5000) { library.catalog.favorites.songs.any { it.id == "al-tidal-lights-01" } != remove }
        }
        toggleFavorite(favorite)
        toggleFavorite(!favorite)
        waitFor(hasContentDescription("Actions for Lonely Machines")).performClick()
        if (!app.music.session!!.downloads.saved("al-tidal-lights-01")) {
            waitFor(hasText("Download song")).performClick()
        } else androidx.test.espresso.Espresso.pressBack()
        tab("Downloads")
        waitFor(hasText("Lonely Machines") and hasClickAction())
        tab("Settings")
        waitFor(hasText("About Plinket")).performScrollTo().performClick()
        waitFor(hasText("What’s new")).performScrollTo().performClick()
        waitFor(hasText("0.2.0"))
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor(hasText("Report a problem")).performScrollTo().performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("Unsaved")
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor(hasText("Discard report")).performClick()
        ui.waitUntil(5000) { app.music.session?.page == Page.About }
        ui.activityRule.scenario.recreate()
        waitFor(hasText("Report a problem"))
        val session = app.music.session!!
        ui.activityRule.scenario.onActivity { activity ->
            session.switch(Section.Albums)
            activity.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.width(385.dp)) { Library(session) }
                }
            }
        }
        waitFor(hasText("Tidal Lights")).performClick()
        waitFor(hasText("Play album")).performScrollTo().assertIsDisplayed()
        waitFor(hasContentDescription("Now playing")).performClick()
        waitFor(hasText("Queue")).performScrollTo().assertIsDisplayed()
    }

    // Run in a second instrumentation process after removing the sample server tunnel.
    @Test fun coldStartOfflineAndSignOut() {
        assumeNotNull(port, InstrumentationRegistry.getArguments().getString("offline"))
        checkSample()
        if (app.music.session!!.section != Section.Albums) tab("Albums")
        waitFor(hasText("Tidal Lights"))
        assertEquals("Overpass", app.audio.now?.title)
        assertTrue(app.audio.shuffled)
        assertTrue(app.audio.position >= 44000)
        tab("Downloads")
        waitFor(hasText("Lonely Machines") and hasClickAction()).performClick()
        ui.waitUntil(15000) { app.audio.playing && app.audio.position > 500 }
        waitFor(hasContentDescription("Pause")).performClick()
        val saved = app.music.session!!.downloads.completed.first().song
        val missing = saved.copy(id = "never-downloaded", title = "Unavailable")
        ui.runOnUiThread { app.audio.play(listOf(missing, saved)) }
        ui.waitUntil(15000) { app.audio.playing && app.audio.now == saved && app.audio.position > 500 }
        ui.onNodeWithContentDescription("Pause").performClick()
        tab("Settings")
        waitFor(hasText("Delete all downloads")).performScrollTo().performClick()
        waitFor(hasText("Delete")).performClick()
        ui.waitUntil(10000) { app.music.session!!.downloads.completed.isEmpty() }
        ui.onNodeWithText("Sign out").performScrollTo().performClick()
        waitFor(hasTestTag("password")).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        ui.onNodeWithContentDescription("Play").assertDoesNotExist()
        assertNull(Account(app).read())
    }

    private fun verifyMediaBrowser() {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val connection = ui.runOnUiThread { MediaBrowser.Builder(app, token).buildAsync() }
        val browser = connection.get(10, TimeUnit.SECONDS)
        try {
            val root = ui.runOnUiThread { browser.getLibraryRoot(null) }.get(10, TimeUnit.SECONDS).value!!
            fun children(id: String) = ui.runOnUiThread { browser.getChildren(id, 0, 100, null) }
                .get(10, TimeUnit.SECONDS).value!!
            val albums = children(root.mediaId).first { it.mediaMetadata.title == "Albums" }
            val record = children(albums.mediaId).first { it.mediaMetadata.title == "Tidal Lights" }
            val song = children(record.mediaId).first { it.mediaMetadata.title == "Overpass" }
            ui.runOnUiThread { browser.setMediaItem(song) }
            ui.waitUntil(5000) { app.audio.now?.title == "Overpass" }
            assertEquals("Lonely Machines", app.audio.songs.first().title)
            assertFalse(app.audio.playing)
        } finally { ui.runOnUiThread { browser.release() } }
    }

    private fun tab(name: String) {
        waitFor(hasText(name) and hasClickAction()).performScrollTo().performClick()
    }

    private fun checkSample() {
        ui.waitUntil(15000) { app.music.session != null }
        val client = app.music.session!!.client
        assertEquals("http://127.0.0.1:$port/", client.base.toString())
        assertEquals("sample", client.user)
    }

    @Suppress("DEPRECATION")
    private fun checkBackground() {
        ui.waitUntil(15000) { app.audio.playing }
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val connection = ui.runOnUiThread { MediaBrowser.Builder(app, token).buildAsync() }
        val controller = connection.get(10, TimeUnit.SECONDS)
        val start = app.audio.position
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        try {
            assertFalse(app.music.foreground)
            ui.waitUntil(15000) { app.audio.playing && app.audio.position > start + 1500 }
            val services = app.getSystemService(ActivityManager::class.java).getRunningServices(100)
            assertTrue(services.any { it.service.className == PlaybackService::class.java.name && it.foreground })
            instrumentation.runOnMainSync { controller.pause() }
            ui.waitUntil(5000) { !app.audio.playing }
            instrumentation.runOnMainSync { controller.play() }
            ui.waitUntil(5000) { app.audio.playing }
        } finally {
            instrumentation.runOnMainSync { controller.release() }
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }

    private fun waitFor(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(timeoutMillis = 15_000) {
            ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        return ui.onNode(matcher)
    }
}
