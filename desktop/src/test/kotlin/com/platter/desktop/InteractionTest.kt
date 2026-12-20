@file:OptIn(ExperimentalTestApi::class)

package com.platter.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.graphics.toPixelMap
import com.platter.desktop.api.Auth
import com.platter.desktop.api.Credentials
import com.platter.desktop.api.Song
import com.platter.desktop.data.SettingsStore
import com.platter.desktop.offline.Transfer
import com.platter.desktop.player.PlayQueue
import com.platter.desktop.ui.LocalPlaybackVisible
import com.platter.desktop.ui.controls
import com.platter.desktop.ui.currentTrackId
import com.platter.desktop.ui.timeline
import com.platter.desktop.ui.PlatterColors
import com.platter.desktop.ui.PlatterTheme
import com.platter.desktop.ui.Shell
import com.platter.desktop.wave.PremiumServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The real window, clicked and typed into: what a listener does, rather than what the controller can do. The test
 * clock is stopped (the wave and spinners animate for ever), so [step] pushes frames by hand while the network and
 * the image loads, which run on real threads, catch up.
 */
class InteractionTest {
    private fun app(fake: FakeSubsonic, configure: com.platter.desktop.data.Settings.() -> Unit = {}): AppController {
        val store = SettingsStore(Files.createTempDirectory("platter-ui-test").resolve("settings.json"))
        store.update {
            withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
            configure()
        }
        return AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
    }

    private fun ComposeUiTest.step(frames: Int = 10) {
        repeat(frames) {
            Thread.sleep(60)
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    private fun ComposeUiTest.open(app: AppController) {
        mainClock.autoAdvance = false
        setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
        step()
    }

    @Test
    fun `a space typed in the search does not reach the window, where it plays and pauses`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            var reachedWindow = 0
            mainClock.autoAdvance = false
            // Stands in for the window's own key handler in Main.kt.
            setContent {
                PlatterTheme {
                    Box(Modifier.fillMaxSize().background(PlatterColors.Black).onKeyEvent {
                        if (it.key == Key.Spacebar) reachedWindow++
                        false
                    }) { Shell(app) }
                }
            }
            step()

            onNode(hasSetTextAction()).performTextInput("abbey")
            onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Spacebar) }
            step()
            assertEquals(0, reachedWindow)
            app.shutdown()
        }
    }

    @Test
    fun `double Shift corrects the selected query or the word before the caret`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            try {
                open(app)
                val field = onNode(hasSetTextAction())
                field.performTextInput("яукщ срудф")
                field.performKeyInput { pressKey(Key.ShiftLeft) }
                assertEquals("яукщ срудф", app.searchQuery)

                field.performKeyInput {
                    pressKey(Key.Escape)
                    repeat(2) { pressKey(Key.ShiftLeft) }
                }
                assertEquals("яукщ chela", app.searchQuery)

                step(1)
                val query = "Яукщ Срудф"
                field.performTextReplacement(query)
                assertEquals(query, app.searchQuery)
                step(1)
                field.performSemanticsAction(SemanticsActions.SetSelection) {
                    assertTrue(it(0, query.length, false))
                }
                step(1)
                field.performKeyInput { repeat(2) { pressKey(Key.ShiftRight) } }
                assertEquals("Zero Chela", app.searchQuery)
                field.performTextInput("abbey")
                assertEquals("abbey", app.searchQuery)
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `search accepts a focused correction and double Shift undoes it`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            try {
                open(app)
                val field = onNode(hasSetTextAction())
                field.performTextInput("teh ")
                step(1)
                runOnIdle {
                    app.focusedEditor.windowMatches = { it == 42L }
                    val snapshot = checkNotNull(app.focusedEditor.snapshot(42L))
                    assertTrue(app.focusedEditor.replace(42L, snapshot.getValue("revision") as Long, "teh ", "the ", "en"))
                }
                step(1)
                assertEquals("the ", app.searchQuery)
                field.performKeyInput { repeat(2) { pressKey(Key.ShiftLeft) } }
                assertEquals("teh ", app.searchQuery)
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `dialog names get automatic correction and double Shift`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            try {
                open(app)
                runOnIdle { app.dialog = AppDialog.NewPlaylist(emptyList()) }
                step()
                val field = onNode(
                    hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("dialog-name")),
                    useUnmergedTree = true,
                )
                field.performTextInput("teh ")
                step(1)
                runOnIdle {
                    app.focusedEditor.windowMatches = { it == 42L }
                    val snapshot = checkNotNull(app.focusedEditor.snapshot(42L))
                    assertTrue(app.focusedEditor.replace(42L, snapshot.getValue("revision") as Long, "teh ", "the ", "en"))
                }
                step(1)
                runOnIdle { assertEquals("the ", app.focusedEditor.snapshot(42L)?.get("prefix")) }
                field.performKeyInput { repeat(2) { pressKey(Key.ShiftLeft) } }
                step(1)
                runOnIdle { assertEquals("teh ", app.focusedEditor.snapshot(42L)?.get("prefix")) }

                // A name-like control shown for a feed URL is deliberately skipped.
                runOnIdle { app.dialog = null }
                step(1)
                runOnIdle { app.dialog = AppDialog.AddPodcast }
                step()
                field.performTextInput("https://feeds.example.invalid/rss")
                step(1)
                runOnIdle { assertNull(app.focusedEditor.snapshot(42L)) }
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `typing a search, pressing Enter, and opening the top result`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)

            onNode(hasSetTextAction()).performTextInput("abbey")
            step(16)
            onNodeWithText("Top result").assertIsDisplayed()
            assertEquals(Screen.Search, app.screen)
            assertTrue(app.recentSearches.isEmpty(), "typing alone is not worth remembering")

            onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
            step()
            assertEquals(listOf("abbey"), app.recentSearches)

            // The card says "Album"; pressing it opens the album.
            onNodeWithText("Album").performClick()
            step()
            assertEquals(Screen.Album("a2"), app.screen)
            app.shutdown()
        }
    }

    @Test
    fun `the search field finds U2 and a single-character title on the next page`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            try {
                open(app)
                val field = onNode(hasSetTextAction())
                field.performTextInput("U2")
                step(16)
                onNodeWithText("Top result").assertIsDisplayed()
                onAllNodesWithText("Artist").onFirst().assertIsDisplayed()
                assertTrue(fake.requestsTo("search3").any { it.queryParameter("query") == "U2" })

                field.performTextReplacement("7")
                val exactHit = onAllNodesWithText("Short Title Artist", substring = true)
                waitUntil(timeoutMillis = 4_000) {
                    step(1)
                    exactHit.fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithText("Top result").assertIsDisplayed()
                exactHit.onFirst().assertIsDisplayed()
                onAllNodesWithText("7 Days", substring = true).assertCountEquals(0)
                assertTrue(fake.requestsTo("search3").any {
                    it.queryParameter("query") == "7" && it.queryParameter("songOffset") == "20"
                })
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `the wheel over the volume control changes the volume`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.setVolume(50)
            step()

            // A turn of the wheel towards the listener (down) is quieter, away from them louder; a notch is five percent.
            onNodeWithContentDescription("Mute").performMouseInput { moveTo(center); scroll(1f) }
            step()
            assertEquals(45, app.player.state.value.volume)
            onNodeWithContentDescription("Mute").performMouseInput { moveTo(center); scroll(-2f) }
            step()
            assertEquals(55, app.player.state.value.volume)

            // It stops at the ends.
            repeat(30) { onNodeWithContentDescription("Mute").performMouseInput { moveTo(center); scroll(-1f) } }
            step()
            assertEquals(100, app.player.state.value.volume)
            app.shutdown()
        }
    }

    @Test
    fun `the side buttons of the mouse go back and forward`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Album("a2"))
            step()
            app.navigate(Screen.Artist("ar1"))
            step()
            assertEquals(Screen.Artist("ar1"), app.screen)

            onRoot().performMouseInput { moveTo(center); press(MouseButton(3)); release(MouseButton(3)) }
            step()
            assertEquals(Screen.Album("a2"), app.screen)

            onRoot().performMouseInput { moveTo(center); press(MouseButton(4)); release(MouseButton(4)) }
            step()
            assertEquals(Screen.Artist("ar1"), app.screen)
            app.shutdown()
        }
    }

    @Test
    fun `the playlist header switches between the privacy icons`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Playlist("p1"))
            step()

            val privateIcon = onNodeWithContentDescription("Private playlist").assertIsDisplayed()
                .captureToImage().toPixelMap()
            onAllNodesWithContentDescription("More").onFirst().performClick()
            step()
            onNodeWithText("Make public").performClick()
            step()

            val publicIcon = onNodeWithContentDescription("Public playlist").assertIsDisplayed()
                .captureToImage().toPixelMap()
            assertEquals(privateIcon.width, publicIcon.width)
            assertEquals(privateIcon.height, publicIcon.height)
            assertTrue((0 until privateIcon.height).any { y ->
                (0 until privateIcon.width).any { x -> privateIcon[x, y] != publicIcon[x, y] }
            })
            onAllNodesWithContentDescription("More").onFirst().performClick()
            step()
            onNodeWithText("Make private").performClick()
            step()

            onNodeWithContentDescription("Private playlist").assertIsDisplayed()
            app.shutdown()
        }
    }

    @Test
    fun `removing a track from its playlist shows a dark confirmation`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Playlist("p1"))
            step()

            onAllNodesWithContentDescription("More")[1].performClick()
            step()
            onNodeWithText("Remove from this playlist").performClick()
            step()

            val confirmation = onNodeWithText("Removed from the playlist").assertIsDisplayed()
                .captureToImage().toPixelMap()
            val graphitePixels = (0 until confirmation.height).sumOf { y ->
                (0 until confirmation.width).count { x -> confirmation[x, y] == PlatterColors.Graphite }
            }
            assertTrue(graphitePixels > confirmation.width * confirmation.height / 2)
            assertEquals(listOf("s4-2", "s5-3"), fake.playlistSongs("p1"))
            app.shutdown()
        }
    }

    @Test
    fun `a marked playlist still appends another copy and checks follow the chosen song`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            try {
                open(app)
                fun choose(id: String) {
                    app.dialog = AppDialog.AddToPlaylist(listOf(Song().apply {
                        this.id = id
                        title = "Same title"
                    }))
                    step()
                }

                choose("s2-1")
                onNodeWithContentDescription("Already in playlist").assertIsDisplayed().performClick()
                step()
                assertEquals(listOf("s2-1", "s2-2", "s2-1"), fake.playlistSongs("p2"))
                assertNull(app.dialog)

                choose("s2-3")
                onAllNodesWithContentDescription("Already in playlist").assertCountEquals(0)
                onAllNodesWithText("Late night").onLast().performClick()
                step()
                choose("s2-3")
                onNodeWithContentDescription("Already in playlist").assertIsDisplayed().performClick()
                step()
                assertEquals(listOf("s1-1", "s4-2", "s5-3", "s2-3", "s2-3"), fake.playlistSongs("p1"))
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `an album goes into a playlist from its menu`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Album("a2"))
            step()

            // The first "More" is the page's own; its menu is what can be done with the whole album.
            onAllNodesWithContentDescription("More")[0].performClick()
            step()
            onNodeWithText("Add to playlist…").performClick()
            step()
            // "Focus" is in the sidebar as well; the dialog is the last of the two.
            onAllNodesWithContentDescription("Already in playlist").assertCountEquals(0)
            onAllNodesWithText("Focus").onLast().performClick()
            step()

            assertEquals(listOf("s2-1", "s2-2", "s2-1", "s2-2", "s2-3", "s2-4", "s2-5"), fake.playlistSongs("p2"))
            assertNull(app.dialog, "the dialog closes once a playlist is chosen")
            onNodeWithText("Added to Focus").assertIsDisplayed()
            app.shutdown()
        }
    }

    @Test
    fun `a new playlist can be started from a song's menu`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Album("a2"))
            step()

            onAllNodesWithContentDescription("More")[1].performClick()
            step()
            onNodeWithText("Add to playlist…").performClick()
            step()
            onNodeWithText("New playlist").performClick()
            step()
            // The search field is still on the page behind; the dialog's is the last.
            onAllNodes(hasSetTextAction()).onLast().performTextInput("Road trip")
            onNodeWithText("Create").performClick()
            step()
            onNodeWithText("Added to Road trip").assertIsDisplayed()
            assertEquals(listOf("s2-1"), fake.playlistSongs("p3"))
            app.shutdown()
        }
    }

    @Test
    fun `settings end with a link to the repository`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 2600) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Settings)
            step()
            onNodeWithText("Source code").assertIsDisplayed()
            onNodeWithText("https://github.com/Timoha589/Platter").assertIsDisplayed()
            onNodeWithText("Open on GitHub").assertIsDisplayed()
            app.shutdown()
        }
    }

    @Test
    fun `settings change what is streamed and what is reported`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 1500) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Settings)
            step()

            // Each choice is a closed list showing the value in use: press it, then press the one wanted. Stream quality
            // and the format are the first two that read "Original" (once the first has changed, the format is the first
            // left); downloads have a quality of their own further down.
            onAllNodesWithText("Original")[0].performClick()
            step()
            onNodeWithText("128 kbps").performClick()
            step()
            onAllNodesWithText("Original")[0].performClick()
            step()
            onNodeWithText("MP3").performClick()
            step()
            onNodeWithText("Track").performClick() // volume levelling, which now starts on Track
            step()
            onNodeWithText("Album").performClick()
            step()
            assertEquals(128, app.maxBitrate)
            assertEquals("mp3", app.streamFormat)
            assertEquals("album", app.replayGain)

            onNodeWithText("AutoMix").assertDoesNotExist()
            assertTrue(app.scrobbling)
            // Crossfade and the equalizer button appear before scrobbling.
            onAllNodes(isToggleable())[2].performClick()
            step()
            assertFalse(app.scrobbling)
            app.shutdown()
        }
    }

    @Test
    fun `transition switches exclude each other and can both be off`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 1500) {
            val store = SettingsStore(Files.createTempDirectory("platter-ui-test").resolve("settings.json"))
            store.update {
                withCredentials(Credentials(PremiumServer.ADDRESS, "tim", Auth.token("pw", "salt"), "salt"))
                localAddress = fake.url
                crossfade = true
                autoMix = true
            }
            val app = AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
            try {
                waitUntil("the local server to be in use") { app.usingLocal }
                app.navigate(Screen.Settings)
                open(app)
                val crossfade = onAllNodes(isToggleable())[0]
                val autoMix = onAllNodes(isToggleable())[1]
                val duration = onNodeWithContentDescription("Crossfade duration")
                assertFalse(app.crossfade)
                assertTrue(app.autoMix)
                duration.assertDoesNotExist()

                crossfade.performClick()
                step()
                assertTrue(app.crossfade)
                assertFalse(app.autoMix)
                duration.assertIsDisplayed()
                duration.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
                step(1)
                onNodeWithText("1 s").assertIsDisplayed()
                duration.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(10f)) }
                step(1)
                onNodeWithText("10 s").assertIsDisplayed()

                autoMix.performClick()
                step()
                assertFalse(app.crossfade)
                assertTrue(app.autoMix)
                duration.assertDoesNotExist()
                val savedAutoMix = store.load()
                assertFalse(savedAutoMix.crossfade)
                assertTrue(savedAutoMix.autoMix)
                assertEquals(10, savedAutoMix.crossfadeDurationSeconds)

                app.player.play(listOf(Song().apply { id = "s1-1" }, Song().apply { id = "s2-1" }))
                waitUntil("AutoMix analysis to be requested") { fake.requestsTo("platterAutoMix").isNotEmpty() }

                autoMix.performClick()
                step()
                onNodeWithText("AutoMix").assertIsDisplayed()
                assertFalse(app.crossfade)
                assertFalse(app.autoMix)
                duration.assertDoesNotExist()
                val savedOff = store.load()
                assertFalse(savedOff.crossfade)
                assertFalse(savedOff.autoMix)
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `home can be rearranged from its own button`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            step()
            assertTrue(HomeSection.RecentlyAdded in app.homeSections)

            // The button is at the foot of a long page, and scrolling to it never settles with the clock stopped:
            // what the button does is open the dialog, so that is what is done here.
            app.dialog = AppDialog.ArrangeHome
            step()
            // Switch "Recently added" off and "Discovery" on, then save.
            onAllNodesWithContentDescription("Shown").let { shown ->
                // Visible sections come in order: Playlists, Made for you, Liked songs, Last played, New releases, Recently added.
                shown[5].performClick()
            }
            onAllNodesWithContentDescription("Hidden")[0].performClick() // Discovery, the first hidden one
            step()
            onNodeWithText("Save").performClick()
            step()

            assertFalse(HomeSection.RecentlyAdded in app.homeSections)
            assertTrue(HomeSection.Discovery in app.homeSections)
            assertNull(app.dialog)
            app.shutdown()
        }
    }

    @Test
    fun `a podcast episode is played from its page and one not fetched yet is asked for`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Podcast("c1"))
            step(14)

            onNodeWithText("Download").performClick()
            step()
            waitUntil("the download to be asked for") { fake.requestsTo("downloadPodcastEpisode").isNotEmpty() }
            assertEquals("e3", fake.requestsTo("downloadPodcastEpisode").single().queryParameter("id"))

            // The first "Play" is the page's own; the next is the first episode's.
            onAllNodesWithContentDescription("Play")[1].performClick()
            step()
            waitUntil("the episode to play") { app.player.state.value.current?.id == "s0-1" }
            assertEquals(Song.KIND_PODCAST, app.player.state.value.current?.kind)
            app.shutdown()
        }
    }

    @Test
    fun `the offer to resume is taken from the window`() = FakeSubsonic().use { fake ->
        kotlinx.coroutines.runBlocking {
            com.platter.desktop.api.SubsonicClient(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
                .savePlayQueue(listOf("s1-1", "s1-2", "s1-3"), 1, 1_000)
        }
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake) { syncQueue = true }
            open(app)
            waitUntil("the offer") { app.resumeOffer != null }
            step()
            onNodeWithText("Pick up where you left off").assertIsDisplayed()
            onNodeWithText("Resume").performClick()
            step()
            waitUntil("the queue to be picked up") { app.player.state.value.current?.id == "s1-2" }
            assertEquals(3, app.player.state.value.queue.songs.size)
            assertNull(app.resumeOffer)
            app.shutdown()
        }
    }

    @Test
    fun `the offer can be dismissed, and syncing is switched on from settings`() = FakeSubsonic().use { fake ->
        kotlinx.coroutines.runBlocking {
            com.platter.desktop.api.SubsonicClient(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
                .savePlayQueue(listOf("s1-1"), 0, 0)
        }
        runDesktopComposeUiTest(1280, 1500) {
            val app = app(fake) { syncQueue = true }
            open(app)
            waitUntil("the offer") { app.resumeOffer != null }
            step()
            onNodeWithContentDescription("Dismiss").performClick()
            step()
            assertNull(app.resumeOffer)
            assertTrue(app.player.state.value.queue.songs.isEmpty(), "dismissing is not accepting")

            app.navigate(Screen.Settings)
            step()
            assertTrue(app.syncQueue)
            // Crossfade, the equalizer button and scrobbling appear before queue sync.
            onAllNodes(isToggleable())[3].performClick()
            step()
            assertFalse(app.syncQueue)
            app.shutdown()
        }
    }

    private fun deemixApp(fake: FakeSubsonic, configure: com.platter.desktop.data.Settings.() -> Unit = {}): AppController {
        val folder = Files.createTempDirectory("platter-ui-dl").toString()
        val store = SettingsStore(Files.createTempDirectory("platter-ui-test").resolve("settings.json"))
        store.update {
            withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
            downloadFolder = folder
            deemixUrl = fake.url
            sealedDeemixPassword = com.platter.desktop.data.Secrets.seal("deemixpw")
            configure()
        }
        return AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"), deezerCatalogUrl = fake.url + "deezer/")
    }

    @Test
    fun `an album is downloaded from its menu, marked, and removed again from the same menu`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = deemixApp(fake)
            open(app)
            app.navigate(Screen.Album("a2"))
            step(14)

            onAllNodesWithContentDescription("More")[0].performClick()
            step()
            onNodeWithText("Download album").performClick()
            step()
            com.platter.desktop.waitUntil("the album to be saved") { (0..4).all { app.isDownloaded("s2-${it + 1}") } }
            step(14)
            assertEquals(5, onAllNodesWithContentDescription("Downloaded").fetchSemanticsNodes().size, "every row says it is saved")

            onAllNodesWithContentDescription("More")[0].performClick()
            step()
            onNodeWithText("Remove downloads").performClick()
            step()
            assertTrue(app.downloadedSongs().isEmpty())
            app.shutdown()
        }
    }

    @Test
    fun `position updates only refresh the visible timeline and track changes reach the controls`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(320, 160) {
            val app = app(fake)
            val player = app.player
            val queue = PlayQueue(listOf(Song().apply { id = "a" }, Song().apply { id = "b" }), 0)
            val visible = mutableStateOf(true)
            val tracks = mutableListOf<String?>()
            val controls = mutableListOf<Int>()
            val positions = mutableListOf<Long>()
            @Composable fun Track() {
                val id = player.currentTrackId().value
                SideEffect { tracks += id }
            }
            @Composable fun Controls() {
                val index = player.controls().value.queue.index
                SideEffect { controls += index }
            }
            @Composable fun Timeline() {
                val position = player.timeline().positionMs
                SideEffect { positions += position }
            }
            try {
                player.restore(queue, 0)
                setContent {
                    Track()
                    Controls()
                    CompositionLocalProvider(LocalPlaybackVisible provides visible.value) { Timeline() }
                }
                waitForIdle()
                val initialTracks = tracks.size
                val initialControls = controls.size
                runOnIdle { player.restore(queue, 500) }
                waitForIdle()
                assertEquals(500L, positions.last())
                assertEquals(initialTracks, tracks.size)
                assertEquals(initialControls, controls.size)
                runOnIdle { visible.value = false }
                waitForIdle()
                runOnIdle { player.restore(queue.jumpTo(1), 900) }
                waitForIdle()
                assertEquals("b", tracks.last())
                assertEquals(1, controls.last())
                assertEquals(500L, positions.last())
                runOnIdle { visible.value = true }
                waitForIdle()
                assertEquals(900L, positions.last())
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `downloads update progress and failures without changing the transfer list`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            try {
                app.navigate(Screen.Downloads)
                open(app)
                val transfers = app.downloader.transfers
                runOnIdle { transfers["first"] = Transfer.Active(0.25f) }
                step(3)
                onNodeWithText("25%").assertIsDisplayed()
                runOnIdle { transfers["first"] = Transfer.Active(0.75f) }
                step(3)
                onNodeWithText("75%").assertIsDisplayed()
                runOnIdle { transfers["first"] = Transfer.Failed("Interrupted") }
                step(3)
                onNodeWithText("Interrupted").assertIsDisplayed()
                onNodeWithText("Retry failed").assertIsDisplayed()
                runOnIdle { transfers["first"] = Transfer.Queued }
                step(3)
                onAllNodesWithText("Retry failed").assertCountEquals(0)
                onNodeWithText("Waiting").assertIsDisplayed()
                runOnIdle { transfers.clear() }
                step(3)
                onAllNodesWithText("In progress").assertCountEquals(0)
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `the downloads screen lists what is saved and plays it`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = deemixApp(fake)
            open(app)
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!.take(2)
            app.download(songs)
            com.platter.desktop.waitUntil("both to be saved") { songs.all { app.isDownloaded(it.id) } }

            onNodeWithText("Downloads").performClick() // the sidebar
            step(14)
            assertEquals(Screen.Downloads, app.screen)
            onNodeWithText("Track 1 of Abbey Road").assertIsDisplayed()
            onNodeWithText("Track 2 of Abbey Road").assertIsDisplayed()

            onAllNodesWithContentDescription("Play")[0].performClick()
            step()
            com.platter.desktop.waitUntil("playback from the disk") { app.player.state.value.isPlaying }
            assertTrue(fake.requestsTo("stream").isEmpty())

            onNodeWithText("Kept for likes").performClick()
            step()
            // The player bar still names the song that plays; the list's rows are the ones marked as downloaded.
            assertTrue(onAllNodesWithContentDescription("Downloaded").fetchSemanticsNodes().isEmpty(), "the filter hides what was not kept for likes")
            app.shutdown()
        }
    }

    @Test
    fun `Deezer in search - preview a track, download one, and open an album to download it after being asked`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 1800) {
            val app = deemixApp(fake)
            open(app)

            onNode(hasSetTextAction()).performTextInput("beatles")
            step(20)
            onNodeWithText("Get from Deezer").assertIsDisplayed()

            // Come Together plays from the library, so the first preview belongs to Here Comes the Sun.
            onAllNodesWithContentDescription("Preview")[0].performClick()
            step()
            assertEquals("TRACK:102", app.previewKey)
            com.platter.desktop.waitUntil("the preview to play") { app.previewState == AppController.PreviewState.PLAYING }
            onAllNodesWithContentDescription("Stop the preview")[0].performClick()
            step()
            assertNull(app.previewKey)

            // Come Together is "In your library"; of the arrows the first is Here Comes the Sun, the second Octopus's Garden.
            onNodeWithText("In your library").assertIsDisplayed()
            onAllNodesWithContentDescription("Download")[1].performClick()
            step()
            com.platter.desktop.waitUntil("the track to be queued") { app.deezerStates["TRACK:103"] == com.platter.desktop.deemix.DeezerHit.State.QUEUED }

            // An album asks first.
            onNodeWithText("Abbey Road").performClick() // the album row opens its page
            step(14)
            assertEquals(Screen.Deezer(com.platter.desktop.deemix.DeezerHit.Kind.ALBUM, 201), app.screen)
            onNodeWithText("Download album").performClick()
            step()
            onNodeWithText("Download “Abbey Road”?").assertIsDisplayed()
            onAllNodesWithText("Download").onLast().performClick()
            step()
            com.platter.desktop.waitUntil("the album to be queued") { app.deezerStates["ALBUM:201"] == com.platter.desktop.deemix.DeezerHit.State.QUEUED }
            assertEquals("Added 8 tracks, 2 already in your library", app.toast)
            app.shutdown()
        }
    }

    @Test
    fun `home sections are dragged by their handle and the order is kept on save`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 1000) {
            val app = app(fake)
            open(app)
            val before = app.homeOrder
            app.dialog = AppDialog.ArrangeHome
            step()

            // The first row goes two places down: the pointer takes it by the handle, moves, lets go.
            val rowPx = 40f * density.density
            onAllNodesWithContentDescription("Drag to reorder", useUnmergedTree = true)[0].performMouseInput {
                // The gesture runs on the test's own clock, which is stopped: a frame after each event lets it see the event.
                moveTo(center)
                mainClock.advanceTimeByFrame()
                press()
                mainClock.advanceTimeByFrame()
                repeat(9) { moveBy(Offset(0f, rowPx * 2.1f / 9)); mainClock.advanceTimeByFrame() }
                release()
                mainClock.advanceTimeByFrame()
            }
            step()
            assertEquals(before, app.homeOrder, "nothing is kept until Save")
            onNodeWithText("Save").performClick()
            step()

            val expected = before.toMutableList().apply { add(2, removeAt(0)) }
            assertEquals(expected, app.homeOrder)
            app.shutdown()
        }
    }

    @Test
    fun `a song's menu opens where it was asked for, not at the left edge of its row`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            app.navigate(Screen.Playlist("p1"))
            step(20)

            fun menuLeft(): Float = onNodeWithText("Instant mix").fetchSemanticsNode().boundsInWindow.left

            // A right-click well along the row: the menu starts at the pointer.
            val row = onAllNodesWithText("Blue Train").onFirst()
            val bounds = row.fetchSemanticsNode().boundsInWindow
            val clickX = 900f
            val clickY = bounds.center.y
            onRoot().performMouseInput { rightClick(Offset(clickX, clickY)) }
            step()
            val atClick = menuLeft()
            assertTrue(kotlin.math.abs(atClick - clickX) < 40f, "menu at x=$atClick for a click at x=$clickX")
            onNodeWithText("Instant mix").performKeyInput { pressKey(Key.Escape) }
            app.dialog = null
            step()
        }
    }

    @Test
    fun `the equalizer button is in the player bar while the equalizer is on, or settings keep it there`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = deemixApp(fake)
            open(app)
            onAllNodesWithContentDescription("Equalizer").assertCountEquals(0)

            app.changeEqualizer(app.equalizer.copy(enabled = true))
            step()
            onNodeWithContentDescription("Equalizer").assertExists()

            app.changeEqualizer(app.equalizer.copy(enabled = false))
            step()
            onAllNodesWithContentDescription("Equalizer").assertCountEquals(0)

            app.changeEqualizerButton(true)
            step()
            onNodeWithContentDescription("Equalizer").assertExists()

            app.changeEqualizerButton(false)
            step()
            onAllNodesWithContentDescription("Equalizer").assertCountEquals(0)
            app.shutdown()
        }
    }

    @Test
    fun `a sound of one's own is saved as a preset, kept, chosen again and deleted`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val dir = Files.createTempDirectory("platter-presets")
            val store = SettingsStore(dir.resolve("settings.json"))
            store.update { withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt")) }
            val app = AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
            open(app)
            app.changeEqualizer(com.platter.desktop.player.EqSettings(enabled = true, preamp = -3f, bands = listOf(4f, 3f) + List(8) { 0f }))
            app.dialog = AppDialog.Equalizer
            step()

            onNodeWithText("Save as preset…").performClick()
            step()
            val nameField = hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("eq-preset-name"))
            onNode(nameField, useUnmergedTree = true).performTextInput("Night drive")
            step()
            onNode(nameField, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
            step()
            assertEquals(listOf("Night drive"), app.eqPresets.map { it.name })
            assertEquals(-3f, app.eqPresets[0].preamp)
            assertEquals(4f, app.eqPresets[0].bands[0])

            // Another sound, then the preset brings its own back.
            onNodeWithText("Rock").performClick()
            step()
            onNodeWithText("Night drive").performClick()
            step()
            assertEquals(-3f, app.equalizer.preamp)
            assertEquals(listOf(4f, 3f) + List(8) { 0f }, app.equalizer.gains())
            app.shutdown()

            // Kept for next time.
            val again = AppController(SettingsStore(dir.resolve("settings.json")), CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
            assertEquals(listOf("Night drive"), again.eqPresets.map { it.name })
            again.deleteEqPreset("Night drive")
            assertTrue(again.eqPresets.isEmpty())
            assertTrue(SettingsStore(dir.resolve("settings.json")).load().eqPresets.isEmpty())
            again.shutdown()
        }
    }

    @Test
    fun `a pasted name with a line break shows in the search field as one line`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            onNode(hasSetTextAction()).performTextInput("abbey\r\n")
            step(16)
            assertEquals("abbey ", app.searchQuery)
            onNodeWithText("Top result").assertIsDisplayed()
            app.shutdown()
        }
    }

    @Test
    fun `a home rail is asked again from the button by its title, and keeps its cards meanwhile`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            app.saveHomeLayout(listOf(HomeSection.RecentlyAdded) + HomeSection.entries.filter { it != HomeSection.RecentlyAdded }, hidden = HomeSection.entries.filter { it != HomeSection.RecentlyAdded }.toSet())
            open(app)
            step()
            fun newest() = fake.requestsTo("getAlbumList2").count { it.queryParameter("type") == "newest" }
            val before = newest()
            assertTrue(before >= 1)
            onNodeWithText("Recently added").assertIsDisplayed()

            onNodeWithContentDescription("Refresh").performClick()
            step()
            assertEquals(before + 1, newest())
            onNodeWithText("Recently added").assertIsDisplayed()
            app.shutdown()
        }
    }

    @Test
    fun `the equalizer is opened from the player bar, shaped by a preset, reset and closed`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = deemixApp(fake) { equalizerButton = true }
            open(app)
            onNodeWithContentDescription("Equalizer").performClick()
            step()
            assertEquals(AppDialog.Equalizer, app.dialog)

            onNodeWithText("Rock").performClick()
            step()
            assertTrue(app.equalizer.enabled)
            assertEquals(com.platter.desktop.player.EqPresets.all.getValue("Rock"), app.equalizer.bands)

            onNodeWithText("Reset").performClick()
            step()
            assertTrue(app.equalizer.gains().all { it == 0f })
            assertTrue(app.equalizer.enabled, "reset levels the bands, it does not switch the equalizer off")

            // One band and then another: the second keeps the first where it was put.
            onNodeWithTag("eq-band-0", useUnmergedTree = true).performMouseInput { click(Offset(width / 2f, 0f)) }
            step()
            onNodeWithTag("eq-band-1", useUnmergedTree = true).performMouseInput { click(Offset(width / 2f, height - 1f)) }
            step()
            assertEquals(com.platter.desktop.player.EqSettings.RANGE_DB, app.equalizer.gains()[0], "the first band stays up")
            assertEquals(-com.platter.desktop.player.EqSettings.RANGE_DB, app.equalizer.gains()[1])
            assertTrue(app.equalizer.gains().drop(2).all { it == 0f }, "the rest stay level")

            onNode(isToggleable()).performClick()
            step()
            assertFalse(app.equalizer.enabled)

            onNodeWithText("Done").performClick()
            step()
            assertNull(app.dialog)
            app.shutdown()
        }
    }

    @Test
    fun `the sidebar and the side panel are dragged to a new width, kept, and put back by a double press`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val store = SettingsStore(Files.createTempDirectory("platter-ui-test").resolve("settings.json"))
            store.update { withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt")) }
            val app = AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
            open(app)
            assertEquals(SIDEBAR_DEFAULT, app.sidebarWidth)

            // Dragging right widens the sidebar; the pointer has to get past the touch slop first, so it moves a good way.
            onNodeWithTag("resize-sidebar").performMouseInput { moveTo(center); press(); moveBy(Offset(100f, 0f)); release() }
            step()
            assertTrue(app.sidebarWidth > SIDEBAR_DEFAULT + 40, "dragged right: ${app.sidebarWidth}")
            assertEquals(app.sidebarWidth, store.load().sidebarWidth, "the width is saved when the drag ends")

            // Far past the limit, the width stops at it.
            onNodeWithTag("resize-sidebar").performMouseInput { moveTo(center); press(); moveBy(Offset(800f, 0f)); release() }
            step()
            assertEquals(SIDEBAR_RANGE.last, app.sidebarWidth)

            // The right panel has a handle only while it is open, and dragging left widens it.
            app.sidePanel = SidePanel.Queue
            step()
            mainClock.advanceTimeBy(500) // the panel slides in; its handle is at rest only once it has
            waitForIdle()
            onNodeWithTag("resize-panel").performMouseInput { moveTo(center); press(); moveBy(Offset(-60f, 0f)); release() }
            step()
            assertTrue(app.panelWidth > PANEL_DEFAULT + 20, "dragged left: ${app.panelWidth}")

            onNodeWithTag("resize-panel").performMouseInput { doubleClick() }
            step()
            assertEquals(PANEL_DEFAULT, app.panelWidth)
            app.shutdown()
        }
    }

    @Test
    fun `the panel under the page of an upright window is dragged taller, kept, and put back by a double press`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(900, 1200) {
            val store = SettingsStore(Files.createTempDirectory("platter-ui-test").resolve("settings.json"))
            store.update { withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt")) }
            val app = AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
            open(app)
            assertEquals(PANEL_HEIGHT_DEFAULT, app.panelHeight)

            app.sidePanel = SidePanel.Queue
            step()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            // Dragging up makes it taller.
            onNodeWithTag("resize-panel").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, -80f)); release() }
            step()
            assertTrue(app.panelHeight > PANEL_HEIGHT_DEFAULT + 30, "dragged up: ${app.panelHeight}")
            assertEquals(app.panelHeight, store.load().panelHeight, "the height is saved when the drag ends")

            // Far past the limit, it stops at it.
            onNodeWithTag("resize-panel").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, -2000f)); release() }
            step()
            assertEquals(PANEL_HEIGHT_RANGE.last, app.panelHeight)

            onNodeWithTag("resize-panel").performMouseInput { doubleClick() }
            step()
            assertEquals(PANEL_HEIGHT_DEFAULT, app.panelHeight)
            app.shutdown()
        }
    }

    @Test
    fun `the words in the full-screen player of an upright window are dragged taller, kept, and put back by a double press`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(900, 1200) {
            val store = SettingsStore(Files.createTempDirectory("platter-ui-test").resolve("settings.json"))
            store.update { withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt")) }
            val app = AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"))
            open(app)
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.player.play(songs, 0)
            Thread.sleep(500)
            app.fullPlayer = true
            app.fullPlayerLyrics = true
            step()
            mainClock.advanceTimeBy(900) // the words come in, and only then has the handle anything to hold
            waitForIdle()
            assertEquals(0, app.wordsHeight, "the window's own split to begin with")

            // Dragging up makes the words taller (the cover above them gives way).
            onNodeWithTag("resize-words").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, -80f)); release() }
            step()
            val dragged = app.wordsHeight
            assertTrue(dragged > 0, "dragged up: $dragged")
            assertEquals(dragged, store.load().wordsHeight, "the height is saved when the drag ends")

            // A second drag goes on from there, not from where the handle first appeared.
            onNodeWithTag("resize-words").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, -20f)); release() }
            step()
            assertTrue(app.wordsHeight > dragged, "a second drag adds to the first: ${app.wordsHeight} after $dragged")
            val twice = app.wordsHeight

            // Far past the limit, it stops short of squeezing the cover away.
            onNodeWithTag("resize-words").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, -2000f)); release() }
            step()
            assertTrue(app.wordsHeight > twice && app.wordsHeight < 1200, "stopped at the limit: ${app.wordsHeight}")

            // Dragged down it goes the other way: shorter words, a larger cover, down to the few lines the words keep.
            onNodeWithTag("resize-words").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, 2000f)); release() }
            step()
            assertTrue(app.wordsHeight in 1 until dragged, "dragged down: ${app.wordsHeight}")
            assertTrue(app.wordsHeight >= 140, "the words keep their least height: ${app.wordsHeight}")

            onNodeWithTag("resize-words").performMouseInput { doubleClick() }
            step()
            assertEquals(0, app.wordsHeight)
            assertEquals(0, store.load().wordsHeight)
            app.shutdown()
        }
    }

    @Test
    fun `the cover in the player bar opens the full-screen player, and Escape closes it`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake)
            open(app)
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.player.play(songs, 0)
            Thread.sleep(500)
            step()
            assertFalse(app.fullPlayer)

            onNodeWithTag("open-full-player").performClick()
            step()
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertTrue(app.fullPlayer)
            onNodeWithText("Now playing").assertIsDisplayed()

            // The lyrics button puts the words where the cover was, and takes them away again.
            assertFalse(app.fullPlayerLyrics)
            onNodeWithTag("full-player-lyrics").performClick()
            step()
            assertTrue(app.fullPlayerLyrics)
            // The button travels with the title while the words come in; a press has to find it where it stays.
            step(60)
            onNodeWithTag("full-player-lyrics").performClick()
            step()
            assertFalse(app.fullPlayerLyrics)

            onRoot().performKeyInput { pressKey(Key.Escape) }
            step()
            assertFalse(app.fullPlayer)
            app.shutdown()
        }
    }
}
