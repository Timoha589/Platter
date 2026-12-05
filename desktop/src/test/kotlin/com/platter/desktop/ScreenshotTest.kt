@file:OptIn(ExperimentalTestApi::class)

package com.platter.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.platter.desktop.api.Auth
import com.platter.desktop.api.Credentials
import com.platter.desktop.api.Song
import com.platter.desktop.data.SettingsStore
import com.platter.desktop.deemix.DeezerHit
import com.platter.desktop.ui.DialogHost
import com.platter.desktop.ui.PlatterColors
import com.platter.desktop.ui.PlatterTheme
import com.platter.desktop.ui.Shell
import com.platter.desktop.ui.dialogAnimationsEnabled
import com.platter.desktop.ui.screens.LoginScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Renders the real screens against the fake server and writes PNGs to
 * build/screenshots, so the design can be looked at without a display session.
 */
class ScreenshotTest {
    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun app(fake: FakeSubsonic?, name: String, wave: Boolean = false, configure: com.platter.desktop.data.Settings.() -> Unit = {}): AppController {
        val store = SettingsStore(Files.createTempDirectory("platter-test").resolve("settings.json"))
        if (fake != null) store.update {
            withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
            configure()
        }
        return AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"), deezerCatalogUrl = (fake?.url ?: "http://127.0.0.1:1/") + "deezer/", waveUrl = if (wave) fake?.waveUrl else null)
    }

    /** Lets network and image loads finish: they run on real threads, outside the test's virtual clock. */
    private fun ComposeUiTest.settle() {
        repeat(25) {
            Thread.sleep(120)
            // With the clock stopped (see [stopClock]) a frame is pushed by hand, so loads still land on screen.
            if (!mainClock.autoAdvance) mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    /**
     * The wave card animates for as long as the app is open, so a test clock that advances by itself never finds the
     * screen idle. Stopping it makes `setContent` return; [settle] then steps frames itself.
     */
    private fun ComposeUiTest.stopClock() {
        mainClock.autoAdvance = false
    }

    private fun ComposeUiTest.shoot(name: String) {
        settle()
        val file = File(outDir, "$name.png")
        // An open dropdown is a second root of its own; it is saved beside the page as <name>-popup.png.
        val roots = onAllNodes(isRoot())
        ImageIO.write(roots[0].captureToImage().toAwtImage(), "png", file)
        assertTrue(file.length() > 2_000, "$name rendered something")
        for (i in 1 until roots.fetchSemanticsNodes().size) {
            ImageIO.write(roots[i].captureToImage().toAwtImage(), "png", File(outDir, "$name-popup$i.png"))
        }
    }

    @Test
    fun `dialogs fade in and out while replacement keeps the backdrop dimmed`() {
        runDesktopComposeUiTest(800, 500) {
            val app = app(null, "dialog-motion")
            val animate = dialogAnimationsEnabled()
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(Color.White)) { DialogHost(app) } } }
            fun capture(name: String) = onRoot().captureToImage().also {
                ImageIO.write(it.toAwtImage(), "png", File(outDir, "dialog-motion-$name.png"))
            }.toPixelMap()

            try {
                runOnIdle { app.dialog = AppDialog.AddToPlaylist(listOf(Song().apply { title = "Track" })) }
                mainClock.advanceTimeBy(64)
                val entering = capture("entering")
                mainClock.advanceTimeBy(180)
                val opened = capture("open")
                val backdrop = opened[16, 16].red
                assertTrue(backdrop in 0.39f..0.41f)
                if (animate) {
                    assertTrue(entering[16, 16].red > backdrop && entering[16, 16].red < 1f)
                    assertTrue(entering[400, 302].red > opened[400, 302].red, "The card fades in with the backdrop")
                } else {
                    assertEquals(backdrop, entering[16, 16].red)
                    assertEquals(opened[400, 302], entering[400, 302])
                }

                onNodeWithText("New playlist").performClick()
                mainClock.advanceTimeByFrame()
                assertEquals(backdrop, capture("replacement")[16, 16].red)
                mainClock.advanceTimeBy(200)
                onNodeWithText("Playlist name").assertIsDisplayed()

                val beforeClose = capture("before-close")
                onNodeWithText("Cancel").performClick()
                mainClock.advanceTimeBy(128)
                val leaving = capture("leaving")
                if (animate) {
                    assertTrue(leaving[16, 16].red > backdrop && leaving[16, 16].red < 1f)
                    assertTrue(leaving[400, 302].red > beforeClose[400, 302].red, "The card fades out with the backdrop")
                } else {
                    assertEquals(1f, leaving[16, 16].red)
                }
                mainClock.advanceTimeBy(120)
                assertEquals(Color.White, capture("closed")[400, 302])

                runOnIdle { app.dialog = AppDialog.Equalizer }
                mainClock.advanceTimeBy(224)
                onRoot().performMouseInput { click(Offset(20f, 20f)) }
                assertEquals(null, app.dialog)
                mainClock.advanceTimeBy(80)
                runOnIdle { app.dialog = AppDialog.NewPlaylist(emptyList()) }
                mainClock.advanceTimeBy(224)
                onNodeWithText("Playlist name").assertIsDisplayed()
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `wave card, lyrics panel and lyric search`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "wave", wave = true)
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            shoot("8-home-wave-idle")

            app.onWaveTapped()
            Thread.sleep(1200)
            shoot("9-home-wave-playing")

            // An album whose songs carry timed lyrics, a few seconds in so a middle line is the sung one.
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.player.play(songs, 0)
            app.sidePanel = SidePanel.Lyrics
            Thread.sleep(2500)
            shoot("10-lyrics-synced")

            app.player.play(listOf(songs[0].also { }), 0)
            app.searchQuery = "come together"
            app.navigate(Screen.Search)
            app.sidePanel = null
            shoot("11-search-in-lyrics")
            app.shutdown()
        }
    }

    @Test
    fun `home rails turn with the arrows, and last played opens as a list`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 1000) {
            val app = app(fake, "rails")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            settle()
            assertEquals(0, onAllNodesWithContentDescription("Scroll right").fetchSemanticsNodes().size, "no arrows until the pointer is over a rail")

            // The first rails hold two cards and need no arrows; "Last played" runs past the edge. With the pointer over
            // it, at its start, only the way forward is offered.
            onRoot().performMouseInput { moveTo(Offset(560f, 260f)) }
            settle()
            assertEquals(0, onAllNodesWithContentDescription("Scroll right").fetchSemanticsNodes().size, "a rail that fits has no arrows")
            onRoot().performMouseInput { moveTo(Offset(800f, 780f)) }
            shoot("44-home-rail-hover")
            assertEquals(0, onAllNodesWithContentDescription("Scroll left").fetchSemanticsNodes().size, "nothing to the left at the start")
            onAllNodesWithContentDescription("Scroll right")[0].performClick()
            repeat(30) { mainClock.advanceTimeByFrame() }
            shoot("45-home-rail-turned")
            assertTrue(onAllNodesWithContentDescription("Scroll left").fetchSemanticsNodes().isNotEmpty(), "after a turn the way back is offered")

            app.navigate(Screen.AlbumList("Last played", "recent"))
            shoot("46-last-played-list")
            app.shutdown()
        }
    }

    @Test
    fun `last played as songs on a Navidrome server`() = FakeSubsonic().use { fake ->
        fake.navidromeHistory = listOf("s2-3", "s4-1", "s1-2", "s6-5", "s2-1", "s5-2", "s3-4", "s0-1")
        runDesktopComposeUiTest(1280, 1000) {
            val app = app(fake, "history") { sealedPassword = com.platter.desktop.data.Secrets.seal("pw") }
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            shoot("47-home-last-played-songs")
            assertTrue(onAllNodesWithText("Track 3 of Abbey Road").fetchSemanticsNodes().isNotEmpty(), "the rail holds the songs played last")

            app.navigate(Screen.AlbumList("Last played", "recent"))
            shoot("48-last-played-songs-list")
            assertTrue(onAllNodesWithText("Track 1 of Kind of Blue").fetchSemanticsNodes().isNotEmpty(), "the page lists the songs, oldest play last")
            app.shutdown()
        }
    }

    @Test
    fun `search, artist, liked, genre and settings`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "pages")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            app.commitSearch("Abbey Road")
            app.commitSearch("Radiohead")

            app.navigate(Screen.Search)
            shoot("12-search-recent")

            app.searchQuery = "abbey"
            shoot("13-search-results")

            // Nothing in the fake matches this spelling; the library's own names put it right.
            app.searchQuery = "Abbey Raod"
            shoot("14-search-typo")

            app.navigate(Screen.Artist("ar0"))
            shoot("15-artist")

            app.navigate(Screen.Liked)
            shoot("16-liked")

            app.navigate(Screen.Genre("Jazz"))
            shoot("17-genre")

            app.navigate(Screen.AlbumList("Most played", "frequent"))
            shoot("18-album-list")

            app.navigate(Screen.Settings)
            shoot("19-settings")
            app.shutdown()
        }
    }

    @Test
    fun `a joint credit, the choice of its artists, and their collaborations`() = FakeSubsonic().use { fake ->
        // Tall enough that the artist page shows its collaborations under the albums.
        runDesktopComposeUiTest(1280, 1300) {
            val app = app(fake, "collaborations")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            app.navigate(Screen.Artist("ar0"))
            app.openArtist("Illenium/Thirty Seconds to Mars", "arj1")
            settle()
            assertTrue(app.dialog is AppDialog.PickArtist)
            shoot("50-pick-artist")

            app.openPickedArtist((app.dialog as AppDialog.PickArtist).artists.first())
            shoot("51-collaborator-page")

            app.navigate(Screen.Artist("ar30"))
            shoot("52-artist-collaborations")
            app.shutdown()
        }
    }

    @Test
    fun `home rails replace skeletons as their own requests finish`() = FakeSubsonic().use { fake ->
        val allowPlaylists = CountDownLatch(1)
        val allowAlbums = CountDownLatch(1)
        val dispatcher = fake.server.dispatcher
        fake.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val gate = when (request.requestUrl?.pathSegments?.lastOrNull()?.removeSuffix(".view")) {
                    "getPlaylists" -> allowPlaylists
                    "getAlbumList2" -> allowAlbums.takeIf { request.requestUrl?.queryParameter("type") == "newest" }
                    else -> null
                }
                if (gate != null && !gate.await(15, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                return dispatcher.dispatch(request)
            }
        }
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "home loading")
            try {
                val visible = setOf(HomeSection.Pinned, HomeSection.RecentlyAdded)
                app.saveHomeLayout(HomeSection.entries, HomeSection.entries.filterNot { it in visible }.toSet())
                app.togglePin("p1")
                stopClock()
                setContent { PlatterTheme { Shell(app) } }
                val skeletons = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))

                shoot("19-home-loading")
                skeletons.assertCountEquals(3) // Two home rails and the sidebar playlists.
                onNodeWithContentDescription("Refresh").assertDoesNotExist()

                allowAlbums.countDown()
                settle()
                skeletons.assertCountEquals(2)
                onNodeWithContentDescription("Refresh").assertExists()

                allowPlaylists.countDown()
                settle()
                skeletons.assertCountEquals(0)
                onAllNodesWithText("Late night").assertCountEquals(2)
            } finally {
                allowAlbums.countDown()
                allowPlaylists.countDown()
                app.shutdown()
            }
        }
    }

    @Test
    fun `screens show their skeletons until content or a terminal state arrives`() = FakeSubsonic().use { fake ->
        class Hold(val path: String, val reply: MockResponse? = null, val offset: Int? = null) {
            val requested = CountDownLatch(1)
            val release = CountDownLatch(1)
        }

        val held = AtomicReference<Hold?>()
        fun albumPage(range: IntRange): MockResponse {
            val albums = range.joinToString(",") { """{"id":"fixture-$it","name":"Fixture album $it","artist":"Fixture artist"}""" }
            return MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[$albums]}}}""")
        }
        val dispatcher = fake.server.dispatcher
        fake.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl
                val path = url?.encodedPath?.removeSuffix(".view")
                val offset = url?.queryParameter("offset")?.toIntOrNull() ?: 0
                val hold = held.get()?.takeIf { path == it.path && (it.offset == null || offset == it.offset) }
                if (hold != null) {
                    hold.requested.countDown()
                    if (!hold.release.await(15, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                    hold.reply?.let { return it.clone() }
                }
                if (path == "/rest/getAlbumList2" && url?.queryParameter("type") == "frequent" && offset == 0) {
                    return albumPage(0..59)
                }
                return dispatcher.dispatch(request)
            }
        }

        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "content skeletons", wave = true) {
                deemixUrl = fake.url
                sealedDeemixPassword = com.platter.desktop.data.Secrets.seal("deemixpw")
            }
            val skeletons = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
            fun verify(hold: Hold, readyText: String, screenshot: String? = null, pendingText: String? = null, show: () -> Unit) {
                held.set(hold)
                try {
                    show()
                    waitUntil("skeleton for ${hold.path}", 8_000) {
                        mainClock.advanceTimeByFrame()
                        hold.requested.count == 0L && skeletons.fetchSemanticsNodes().isNotEmpty() &&
                            (pendingText == null || onAllNodesWithText(pendingText).fetchSemanticsNodes().isNotEmpty())
                    }
                    if (screenshot != null) {
                        mainClock.advanceTimeBy(400)
                        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(outDir, "$screenshot.png"))
                    }
                } finally {
                    hold.release.countDown()
                    held.set(null)
                }
                waitUntil("$readyText after ${hold.path}", 8_000) {
                    mainClock.advanceTimeByFrame()
                    skeletons.fetchSemanticsNodes().isEmpty() && onAllNodesWithText(readyText).fetchSemanticsNodes().isNotEmpty()
                }
            }

            try {
                stopClock()
                app.choose("library.tab", "Playlists")
                app.navigate(Screen.Library)
                verify(Hold("/rest/getPlaylists"), "Late night", "skeleton-playlists") {
                    setContent { PlatterTheme { Shell(app) } }
                }
                verify(Hold("/rest/getArtists"), "Miles Davis", "skeleton-library-artists") {
                    onNodeWithText("Artists").performClick()
                }
                verify(Hold("/rest/getGenres"), "Jazz") { onNodeWithText("Genres").performClick() }
                verify(Hold("/rest/getAlbum"), "Kind of Blue", "skeleton-album") {
                    runOnIdle { app.navigate(Screen.Album("a0")) }
                }
                verify(Hold("/rest/getTopSongs"), "Popular", "skeleton-artist-section") {
                    runOnIdle { app.navigate(Screen.Artist("ar0")) }
                }
                verify(Hold("/rest/getPlaylist"), "Late night", "skeleton-playlist") {
                    runOnIdle { app.navigate(Screen.Playlist("p1")) }
                }
                verify(Hold("/rest/getStarred2"), "Liked Songs") { runOnIdle { app.navigate(Screen.Liked) } }
                verify(Hold("/rest/getStarred2"), "Daft Punk") {
                    runOnIdle { app.forgetLiked(); app.navigate(Screen.LikedArtists) }
                }
                verify(Hold("/rest/getPodcasts"), "Tech Talk") { runOnIdle { app.navigate(Screen.Podcast("c1")) } }
                verify(Hold("/deezer/album/201"), "Abbey Road") {
                    runOnIdle { app.navigate(Screen.Deezer(DeezerHit.Kind.ALBUM, 201)) }
                }
                verify(Hold("/rest/getAlbumList2", MockResponse().setResponseCode(503)), "Could not load this", "skeleton-genre") {
                    runOnIdle { app.navigate(Screen.Genre("Jazz")) }
                }
                verify(Hold("/rest/getAlbumList2", albumPage(IntRange.EMPTY)), "Nothing here yet") {
                    runOnIdle { app.navigate(Screen.Genre("Empty")) }
                }
                verify(Hold("/rest/getAlbumList2", albumPage(60..60), offset = 60), "Fixture album 60", pendingText = "Fixture album 57") {
                    runOnIdle { app.navigate(Screen.AlbumList("Most played", "frequent")) }
                    waitUntil("first page of albums", 8_000) {
                        mainClock.advanceTimeByFrame()
                        onAllNodesWithText("Fixture album 0").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasAnyDescendant(hasText("Fixture album 0")))
                        .performScrollToIndex(56)
                }
                verify(Hold("/rest/search3"), "Abbey Road", "skeleton-search") {
                    runOnIdle { app.searchQuery = "abbey"; app.navigate(Screen.Search) }
                }
                verify(Hold("/wave/lyrics/search"), "In lyrics", pendingText = "In lyrics") {
                    runOnIdle { app.searchQuery = "come together" }
                }
                verify(Hold("/api/search-all"), "Get from Deezer", pendingText = "Get from Deezer") {
                    runOnIdle { app.searchQuery = "beatles" }
                }
                verify(Hold("/rest/getLyricsBySongId"), "Line 1 of the song", "skeleton-lyrics") {
                    runOnIdle {
                        app.player.play(listOf(Song().apply { id = "s2-1"; title = "Come Together" }))
                        app.sidePanel = SidePanel.Lyrics
                    }
                }
            } finally {
                app.shutdown()
            }
        }
    }

    @Test
    fun `home sections, library tabs and the song menu`() = FakeSubsonic().use { fake ->
        // Someone else's playlist, so the sidebar has its "Public playlists" section under the listener's own.
        fake.addPublicPlaylist("p9", "Sunday jazz", owner = "anna")
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "home")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            app.togglePin("p1")
            shoot("20-home-default")

            app.saveHomeLayout(HomeSection.entries, emptySet())
            shoot("21-home-everything")

            app.navigate(Screen.Library)
            // The clock is stopped, so a screen reaches the tree only when a frame is pushed.
            settle()
            onNodeWithText("Genres").performClick()
            shoot("22-library-genres")
            // The sidebar has a "Playlists" heading too; the chip is the second.
            onAllNodesWithText("Playlists")[1].performClick()
            shoot("23-library-playlists")

            app.navigate(Screen.Playlist("p1"))
            settle()
            shoot("24-playlist")
            onAllNodesWithContentDescription("More")[1].performClick()
            shoot("25-song-menu")
            app.shutdown()
        }
    }

    @Test
    fun `dialogs and the toast`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "dialogs")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.navigate(Screen.Album("a2"))
            app.player.play(songs, 1)
            Thread.sleep(800)

            app.dialog = AppDialog.AddToPlaylist(listOf(songs[1]))
            shoot("26-dialog-add-to-playlist")
            app.dialog = AppDialog.NewPlaylist(emptyList())
            shoot("27-dialog-new-playlist")
            app.dialog = AppDialog.TrackInfo(songs[1])
            shoot("29-dialog-track-info")
            app.dialog = AppDialog.ArrangeHome
            shoot("30-dialog-arrange-home")
            app.dialog = null
            app.showToast("Added to Late night")
            shoot("31-toast")
            app.shutdown()
        }
    }

    @Test
    fun `update dialog and the version in settings`() = FakeSubsonic().use { fake ->
        val github = okhttp3.mockwebserver.MockWebServer()
        val body = ByteArray(400_000)
        github.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse =
                if (request.path!!.startsWith("/releases")) okhttp3.mockwebserver.MockResponse().setBody(
                    """[{"tag_name":"v1.1.0","body":"- Platter updates itself from GitHub
- Remembers the window, the page and the queue
- Eight languages","draft":false,"prerelease":false,
                        "assets":[{"name":"Platter-1.1.0.msi","browser_download_url":"${github.url("/Platter-1.1.0.msi")}","size":${body.size}}]}]"""
                ) else okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(body)).throttleBody(40_000, 1, java.util.concurrent.TimeUnit.SECONDS)
        }
        github.start()
        try {
            runDesktopComposeUiTest(1280, 800) {
                val store = SettingsStore(Files.createTempDirectory("platter-test").resolve("settings.json"))
                store.update { withCredentials(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt")) }
                val updater = com.platter.desktop.update.Updater(
                    Files.createTempDirectory("platter-update"), "1.0.0", github.url("/releases").toString(), launch = { _, _ -> },
                )
                val app = AppController(store, CoroutineScope(SupervisorJob() + Dispatchers.Main), vlcArgs = listOf("--aout=dummy"), deezerCatalogUrl = fake.url + "deezer/", updater = updater)
                stopClock()
                setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
                app.navigate(Screen.Settings)
                // The look at start has found the release and put its dialog up.
                shoot("update-1-offer")
                assertEquals(AppDialog.Update, app.dialog)

                app.installUpdate()
                shoot("update-2-downloading")
                app.shutdown()
            }
        } finally {
            github.shutdown()
        }
    }

    @Test
    fun `podcasts, radio, the resume offer and the player on an episode and a station`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            // Something another device left on the server, to be offered on start.
            kotlinx.coroutines.runBlocking {
                com.platter.desktop.api.SubsonicClient(Credentials(fake.url, "tim", Auth.token("pw", "salt"), "salt"))
                    .savePlayQueue(listOf("s2-1", "s2-2", "s2-3"), 1, 83_000)
            }
            val app = app(fake, "stage2") { syncQueue = true; syncSeconds = 60; localAddress = fake.url }
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            settle()
            shoot("32-resume-offer")

            app.dismissResume()
            app.navigate(Screen.Library)
            settle()
            shoot("33-library")

            app.navigate(Screen.Podcast("c1"))
            shoot("35-podcast-page")

            app.dialog = AppDialog.AddPodcast
            shoot("36-dialog-add-podcast")
            app.dialog = AppDialog.EditStation(null)
            shoot("37-dialog-add-station")
            app.dialog = null

            val channel = kotlinx.coroutines.runBlocking { app.client!!.podcastChannel("c1") }
            app.playEpisodes(channel.episodes!!, 0, channel)
            Thread.sleep(1_200)
            shoot("38-player-on-an-episode")

            app.playStation(kotlinx.coroutines.runBlocking { app.client!!.radioStations() }.first())
            Thread.sleep(1_200)
            shoot("39-player-on-a-station")

            app.navigate(Screen.Settings)
            settle()
            shoot("40-settings")
            // A dropdown over a settings card: the menu is a step above the card, so it does not melt into it.
            onAllNodesWithText("Original")[0].performClick()
            shoot("40b-settings-dropdown")
            app.shutdown()
        }
    }

    @Test
    fun `downloads, Deezer in search and on its pages, and the equalizer`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val folder = Files.createTempDirectory("platter-shots-dl").toString()
            val app = app(fake, "stage3") {
                downloadFolder = folder
                deemixUrl = fake.url
                sealedDeemixPassword = com.platter.desktop.data.Secrets.seal("deemixpw")
            }
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }

            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            // One song of another album too: it stands alone in the list, with no album header.
            val lone = kotlinx.coroutines.runBlocking { app.client!!.album("a1") }.songs!!.take(1)
            app.download(songs + lone)
            val end = System.currentTimeMillis() + 15_000
            while ((songs + lone).any { !app.isDownloaded(it.id) } && System.currentTimeMillis() < end) Thread.sleep(100)
            app.navigate(Screen.Album("a2"))
            shoot("41-album-with-downloads")

            app.navigate(Screen.Downloads)
            shoot("42-downloads")

            // Something still on its way, so the progress rows are drawn.
            app.download((1..3).map { n -> songs.first().let { s -> com.platter.desktop.api.Song().apply { id = "slow$n"; title = "Slow song $n"; artist = s.artist; album = "Slow album"; track = n; suffix = "wav" } } })
            Thread.sleep(1_500)
            shoot("43-downloads-in-progress")
            app.downloader.cancelAll()

            app.searchQuery = "beatles"
            app.navigate(Screen.Search)
            Thread.sleep(1_500)
            shoot("44-search-with-deezer")

            app.navigate(Screen.Deezer(com.platter.desktop.deemix.DeezerHit.Kind.ARTIST, 1))
            shoot("45-deezer-artist")
            app.navigate(Screen.Deezer(com.platter.desktop.deemix.DeezerHit.Kind.ALBUM, 201))
            shoot("46-deezer-album")
            app.dialog = AppDialog.ConfirmDeezer(com.platter.desktop.deemix.DeezerHit(com.platter.desktop.deemix.DeezerHit.Kind.ARTIST, 1, "Beatles", "", "", null, null))
            shoot("47-dialog-download-artist")

            app.dialog = AppDialog.Equalizer
            app.chooseEqPreset("Rap")
            app.saveEqPreset("Night drive")
            app.chooseEqPreset("Rock")
            shoot("48-equalizer")
            app.dialog = null
            app.shutdown()
        }
    }

    @Test
    fun `login, home, album, queue`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val signedOut = app(null, "out")
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { LoginScreen(signedOut) } } }
            shoot("1-login")
        }

        runDesktopComposeUiTest(1280, 800) {
            val signedOut = app(null, "out")
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { LoginScreen(signedOut) } } }
            settle()
            onNodeWithTag("premium-offer").performClick()
            shoot("1-login-premium")
        }

        // Signed out with servers kept: the list to pick from.
        runDesktopComposeUiTest(1280, 800) {
            val kept = app(fake, "kept") {
                servers = listOf(
                    com.platter.desktop.data.SavedServer("a", "Timoha Premium", "https://music.timoha.top", "tim", null, null),
                    com.platter.desktop.data.SavedServer("b", null, "http://192.168.1.5:4533", "anna", null, null),
                )
                withCredentials(null)
            }
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { LoginScreen(kept) } } }
            shoot("1-login-servers")
        }

        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "in")
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            shoot("2-home")

            app.navigate(Screen.Album("a2"))
            shoot("3-album")

            app.navigate(Screen.Library)
            shoot("4-library")

            app.navigate(Screen.Artist("ar0"))
            shoot("5-artist")

            app.searchQuery = "abbey"
            app.navigate(Screen.Search)
            shoot("6-search")

            app.navigate(Screen.Playlist("p1"))
            app.sidePanel = SidePanel.Queue
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.player.play(songs, 1)
            Thread.sleep(1500)
            shoot("7-playlist-queue-playing")
            app.shutdown()
        }
    }
    @Test
    fun `lyrics pour into place and wait in dots`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(1280, 800) {
            val app = app(fake, "lyrics-motion")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            // The fake's tracks are four seconds long, so everything here has to happen quickly in real time.
            fun frames(n: Int) = repeat(n) { mainClock.advanceTimeByFrame(); waitForIdle() }
            fun capture(name: String) = ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(outDir, "$name.png"))
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.player.play(songs, 0)
            app.sidePanel = SidePanel.Lyrics
            Thread.sleep(500)
            frames(40)

            // A step to line 2: the column has jumped and each line is walking back to where it was.
            app.player.seekMs(1600)
            Thread.sleep(250)
            // Frames a tenth of a second apart: the lines under the sung one set off one after another.
            for (step in 1..5) {
                frames(8)
                capture("18-lyrics-pouring-$step")
            }

            // The second song opens with nine seconds of nothing.
            app.player.play(songs, 1)
            Thread.sleep(700)
            frames(40)
            capture("18-lyrics-dots")
            app.shutdown()
        }
    }

    @Test
    fun `an upright window puts the lyrics and the queue under the page`() = FakeSubsonic().use { fake ->
        runDesktopComposeUiTest(900, 1200) {
            val app = app(fake, "portrait")
            stopClock()
            setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
            val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
            app.player.play(songs, 0)
            app.sidePanel = SidePanel.Lyrics
            Thread.sleep(2500)
            shoot("12-portrait-lyrics")
            app.sidePanel = SidePanel.Queue
            shoot("13-portrait-queue")
            app.sidePanel = null
            shoot("14-portrait-closed")
            app.shutdown()
        }
    }

    @Test
    fun `the full-screen player, wide and upright, and a track change half way`() = FakeSubsonic().use { fake ->
        for ((w, h, name) in listOf(Triple(1280, 800, "wide"), Triple(900, 1200, "upright"))) {
            runDesktopComposeUiTest(w, h) {
                val app = app(fake, "full-$name")
                stopClock()
                setContent { PlatterTheme { Box(Modifier.fillMaxSize().background(PlatterColors.Black)) { Shell(app) } } }
                val songs = kotlinx.coroutines.runBlocking { app.client!!.album("a2") }.songs!!
                app.player.play(songs, 1)
                Thread.sleep(800)
                app.player.toggle() // the fake's tracks are 4 s long; held still, the picture is not a track change
                Thread.sleep(300)
                app.fullPlayer = true
                shoot("15-full-$name")

                // The words where the cover was.
                app.fullPlayerLyrics = true
                repeat(18) { mainClock.advanceTimeByFrame(); waitForIdle() }
                ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(outDir, "17-full-$name-lyrics-moving.png"))
                shoot("17-full-$name-lyrics")
                // Dragged: an upright window's words made taller, the cover above them smaller.
                if (name == "upright") {
                    app.resizeWords(800)
                    shoot("17-full-upright-lyrics-taller")
                    app.resizeWords(1)
                    shoot("17-full-upright-lyrics-shorter")
                    app.resizeWords(0)
                }
                app.fullPlayerLyrics = false
                shoot("17-full-$name-lyrics-closed")

                // The next track, caught while the cover is still on its way.
                app.player.next()
                repeat(14) {
                    Thread.sleep(20)
                    mainClock.advanceTimeByFrame()
                    waitForIdle()
                }
                ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(outDir, "16-full-$name-turning.png"))

                if (name == "upright") {
                    app.fullPlayerLyrics = true
                    repeat(38) { mainClock.advanceTimeByFrame(); waitForIdle() }
                    app.player.next()
                    repeat(14) { frame ->
                        Thread.sleep(20)
                        mainClock.advanceTimeByFrame()
                        waitForIdle()
                        if (frame == 7 || frame == 13) {
                            val file = File(outDir, "16-full-upright-lyrics-turning-$frame.png")
                            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", file)
                        }
                    }
                }

                app.shutdown()
            }
        }
    }
}
