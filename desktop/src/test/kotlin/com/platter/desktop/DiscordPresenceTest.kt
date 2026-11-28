package com.platter.desktop

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.platter.desktop.api.Song
import com.platter.desktop.discord.DiscordArtwork
import com.platter.desktop.discord.DiscordPipe
import com.platter.desktop.discord.DiscordPresence
import com.platter.desktop.discord.WindowsDiscordPipe
import com.platter.desktop.player.PlayQueue
import com.platter.desktop.player.PlayerState
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.UUID
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscordPresenceTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `publishes music when Discord opens and clears on stop or cancellation`() = runTest {
        val player = MutableStateFlow(PlayerState())
        val pipe = TestPipe()
        var attempts = 0
        val presence = DiscordPresence { if (++attempts == 1) null else pipe }
        val job = launch { presence.share(player) }
        runCurrent()
        assertEquals(0, attempts)

        player.value = playing("First track")
        advanceTimeBy(6_000)
        val handshake = pipe.messages.first()
        assertEquals(0, handshake.first)
        assertEquals("1575695830487138464", handshake.second["client_id"].asString)
        val first = pipe.activities.single().asJsonObject
        assertEquals(2, first["type"].asInt)
        assertEquals("First track", first["details"].asString)
        assertEquals("Исполнитель", first["state"].asString)

        player.value = player.value.copy(positionMs = 600)
        advanceTimeBy(600)
        assertEquals(1, pipe.activities.size)

        player.value = playing("Ж".repeat(80) + "🎵")
        advanceTimeBy(600)
        assertEquals("Ж".repeat(64), pipe.activities.last().asJsonObject["details"].asString)

        player.value = player.value.copy(isPlaying = false)
        advanceTimeBy(600)
        assertTrue(pipe.activities.last().isJsonNull)

        player.value = playing("X")
        advanceTimeBy(600)
        assertEquals("X\u200b", pipe.activities.last().asJsonObject["details"].asString)
        job.cancelAndJoin()
        assertTrue(pipe.activities.last().isJsonNull)
        assertTrue(pipe.closed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `timeline follows seeks and keeps the listening card while paused`() = runTest {
        val player = MutableStateFlow(playing("First track").copy(positionMs = 30_000, durationMs = 180_000))
        val pipe = TestPipe()
        val epoch = 1_800_000_000_000L
        var sampledAtMs = 0L
        val job = launch {
            DiscordPresence(
                wallTimeMs = { (epoch + testScheduler.currentTime).also { sampledAtMs = it } },
                monotonicTimeNanos = { MILLISECONDS.toNanos(testScheduler.currentTime) },
            ) { pipe }.share(player)
        }
        fun assertTimeline(positionMs: Long) {
            val timestamps = pipe.activities.last().asJsonObject.getAsJsonObject("timestamps")
            assertEquals(sampledAtMs - positionMs, timestamps["start"].asLong)
            assertEquals(sampledAtMs - positionMs + 180_000, timestamps["end"].asLong)
        }

        advanceTimeBy(500)
        assertTimeline(30_000)
        player.value = player.value.copy(positionMs = 30_500)
        advanceTimeBy(500)
        assertEquals(1, pipe.activities.size)

        // A seek shorter than the drift threshold still has to adjust the bar.
        player.value = player.value.copy(positionMs = 31_500, timelineRevision = 1)
        advanceTimeBy(500)
        assertEquals(2, pipe.activities.size)
        assertTimeline(31_500)

        player.value = player.value.copy(isPlaying = false, pausedAtNanos = MILLISECONDS.toNanos(testScheduler.currentTime))
        advanceTimeBy(500)
        assertEquals(3, pipe.activities.size)
        assertTimeline(31_500)
        assertEquals("Исполнитель", pipe.activities.last().asJsonObject["state"].asString)
        advanceTimeBy(4_500)
        assertEquals(3, pipe.activities.size)
        advanceTimeBy(500)
        assertEquals(4, pipe.activities.size)
        assertTimeline(31_500)

        player.value = player.value.copy(isPlaying = true, pausedAtNanos = null)
        advanceTimeBy(500)
        assertTimeline(31_500)
        assertEquals("Исполнитель", pipe.activities.last().asJsonObject["state"].asString)

        // A new pause gets its own five minutes. Seeking while paused keeps the same deadline.
        player.value = player.value.copy(isPlaying = false, pausedAtNanos = MILLISECONDS.toNanos(testScheduler.currentTime))
        advanceTimeBy(299_000)
        player.value = player.value.copy(positionMs = 90_000, timelineRevision = 2)
        advanceTimeBy(500)
        assertTimeline(90_000)
        assertEquals("Исполнитель", pipe.activities.last().asJsonObject["state"].asString)
        advanceTimeBy(1_000)
        assertTrue(pipe.activities.last().isJsonNull)

        player.value = player.value.copy(isPlaying = true, pausedAtNanos = null)
        advanceTimeBy(500)
        assertTimeline(90_000)
        job.cancelAndJoin()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `expired pause stays hidden when Discord reconnects`() = runTest {
        val player = MutableStateFlow(playing("First track").copy(
            isPlaying = false,
            pausedAtNanos = MILLISECONDS.toNanos(-299_000),
        ))
        val pipe = TestPipe()
        var attempts = 0
        val job = launch {
            DiscordPresence(monotonicTimeNanos = { MILLISECONDS.toNanos(testScheduler.currentTime) }) {
                if (++attempts == 1) null else pipe
            }.share(player)
        }
        advanceTimeBy(6_000)
        assertEquals(1, attempts)
        assertTrue(pipe.activities.isEmpty())

        player.value = player.value.copy(isPlaying = true, pausedAtNanos = null)
        advanceTimeBy(500)
        assertEquals("First track", pipe.activities.single().asJsonObject["details"].asString)
        job.cancelAndJoin()
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `artwork follows the playing album and never delays the text status`() = runTest {
        val player = MutableStateFlow(playing("First track", "first"))
        val pipe = TestPipe()
        val lookups = mutableListOf<String>()
        val cover = "https://coverartarchive.org/release/example/front-500"
        val job = launch {
            DiscordPresence { pipe }.share(player) { albumId ->
                lookups += albumId
                when (albumId) {
                    "first" -> {
                        delay(3_000)
                        "https://coverartarchive.org/release/skipped/front-500"
                    }
                    "second" -> cover
                    else -> throw IOException("No artwork available")
                }
            }
        }

        advanceTimeBy(1_000)
        val first = pipe.activities.single().asJsonObject
        assertEquals("First track", first["details"].asString)
        assertNull(first.getAsJsonObject("assets"))

        player.value = playing("Second track", "second")
        advanceTimeBy(1_500)
        val second = pipe.activities.last().asJsonObject
        assertEquals("Second track", second["details"].asString)
        assertEquals(cover, second.getAsJsonObject("assets")["large_image"].asString)
        assertEquals("second", second.getAsJsonObject("assets")["large_text"].asString)

        player.value = playing("Track without a cover", "unavailable")
        advanceTimeBy(1_500)
        val withoutCover = pipe.activities.last().asJsonObject
        assertEquals("Track without a cover", withoutCover["details"].asString)
        assertNull(withoutCover.getAsJsonObject("assets"))
        assertTrue(pipe.messages.none { it.second.toString().contains("/skipped/") })

        player.value = playing("Same album again", "second")
        advanceTimeBy(600)
        assertEquals(cover, pipe.activities.last().asJsonObject.getAsJsonObject("assets")["large_image"].asString)
        assertEquals(listOf("first", "second", "unavailable"), lookups)
        job.cancelAndJoin()
    }

    @Test
    fun `archive cover uses a MusicBrainz release ID and requires a reachable image`() = MockWebServer().use { archive ->
        val artwork = DiscordArtwork(archive.url("/").toString())
        assertNull(runBlocking { artwork.cover("https://example.com/private.jpg") })
        assertEquals(0, archive.requestCount)

        val id = "76df3287-6cda-33eb-8e9a-044b5e15ffdd"
        val path = "/release/$id/front-500"
        archive.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg"))
        assertEquals(archive.url(path).toString(), runBlocking { artwork.cover(id.uppercase()) })
        val request = archive.takeRequest()
        assertEquals("HEAD", request.method)
        assertEquals(path, request.path)
        assertNull(request.getHeader("Authorization"))

        archive.enqueue(MockResponse().setResponseCode(404))
        assertNull(runBlocking { artwork.cover(id) })
    }

    @Test
    fun `Windows pipe reads without blocking and writes to the connected client`() {
        if (!WindowsDiscordPipe.supported) return
        val kernel = Kernel32.INSTANCE
        val path = """\\.\pipe\platter-discord-test-${UUID.randomUUID()}"""
        val server = kernel.CreateNamedPipe(
            path, WinBase.PIPE_ACCESS_DUPLEX, WinBase.PIPE_TYPE_BYTE or WinBase.PIPE_NOWAIT,
            1, 4096, 4096, 0, null,
        )
        assertNotEquals(WinBase.INVALID_HANDLE_VALUE, server)
        try {
            assertNotNull(WindowsDiscordPipe.openPath(path)).use { client ->
                assertTrue(kernel.ConnectNamedPipe(server, null) || kernel.GetLastError() == WinError.ERROR_PIPE_CONNECTED)
                assertContentEquals(byteArrayOf(), client.read(8))

                val transferred = IntByReference()
                val reply = byteArrayOf(1, 2, 3)
                assertTrue(kernel.WriteFile(server, reply, reply.size, transferred, null))
                assertContentEquals(reply, client.read(8))

                client.write(reply)
                val buffer = ByteArray(reply.size)
                assertTrue(kernel.ReadFile(server, buffer, buffer.size, transferred, null))
                assertEquals(reply.size, transferred.value)
                assertContentEquals(reply, buffer)

                assertTrue(kernel.DisconnectNamedPipe(server))
                assertFailsWith<IOException> { client.read(8) }
            }
        } finally {
            kernel.CloseHandle(server)
        }
    }

    private fun playing(title: String, albumId: String? = null): PlayerState {
        val song = Song().apply {
            this.title = title
            displayArtist = "Исполнитель"
            this.albumId = albumId
            album = albumId
        }
        return PlayerState(queue = PlayQueue(listOf(song), 0), isPlaying = true)
    }

    private class TestPipe : DiscordPipe {
        private val inbound = ArrayDeque<Byte>()
        val messages = mutableListOf<Pair<Int, JsonObject>>()
        val activities get() = messages.filter { it.first == 1 }.map { it.second.getAsJsonObject("args")["activity"] }
        var closed = false
            private set

        override fun read(size: Int): ByteArray = ByteArray(minOf(size, inbound.size, 4)) { inbound.removeFirst() }

        override fun write(bytes: ByteArray) {
            val buffer = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
            val opcode = buffer.int
            val payload = ByteArray(buffer.int).also { buffer.get(it) }
            val json = JsonParser.parseString(payload.toString(Charsets.UTF_8)).asJsonObject
            messages += opcode to json
            if (opcode == 0) {
                val ready = """{"cmd":"DISPATCH","evt":"READY"}""".toByteArray(Charsets.UTF_8)
                val frame = ByteBuffer.allocate(8 + ready.size).order(LITTLE_ENDIAN)
                inbound.addAll(frame.putInt(1).putInt(ready.size).put(ready).array().asList())
            }
        }

        override fun close() {
            closed = true
        }
    }
}
