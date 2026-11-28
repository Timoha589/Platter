package com.platter.desktop.discord

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.platter.desktop.player.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Uses the local Discord client for Rich Presence without signing in to Discord from Platter. */
internal class DiscordPresence(
    private val wallTimeMs: () -> Long = System::currentTimeMillis,
    private val monotonicTimeNanos: () -> Long = System::nanoTime,
    private val openPipe: () -> DiscordPipe? = { WindowsDiscordPipe.open() },
) {
    suspend fun share(player: StateFlow<PlayerState>, artwork: suspend (String) -> String? = { null }) {
        val covers = LinkedHashMap<String, String>()
        suspend fun cover(albumId: String): String? {
            return withTimeoutOrNull(4_000) {
                try {
                    artwork(albumId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            player.first { it.discordTrack(monotonicTimeNanos()) != null }
            try {
                openPipe()?.use { pipe -> DiscordRpc(pipe, wallTimeMs, monotonicTimeNanos).share(player, covers, ::cover) }
            } catch (_: IOException) {
                // Discord can be closed or restarted at any time.
            }
            delay(5_000)
        }
    }
}

internal interface DiscordPipe : Closeable {
    /** Returns up to [size] bytes, or no bytes if Discord hasn't written anything yet. */
    fun read(size: Int): ByteArray
    fun write(bytes: ByteArray)
}

private data class Track(
    val id: String?,
    val title: String,
    val artist: String?,
    val albumId: String?,
    val album: String?,
)

private data class Timeline(
    val startMs: Long,
    val endMs: Long,
    val revision: Long,
    val pausedAtNanos: Long?,
    val anchoredAtNanos: Long,
)

private data class Activity(val track: Track, val cover: String?, val timeline: Timeline?)

private val pauseTimeoutNanos = TimeUnit.MINUTES.toNanos(5)
private val pausedTimelineRefreshNanos = TimeUnit.SECONDS.toNanos(5)

private fun PlayerState.discordTrack(nowNanos: Long): Track? {
    if (error != null) return null
    if (!isPlaying) {
        val pausedAt = pausedAtNanos ?: return null
        if (nowNanos - pausedAt >= pauseTimeoutNanos) return null
    }
    val song = current?.takeIf { it.isMusic && !it.isVideo } ?: return null
    val title = song.title?.discordText() ?: return null
    return Track(song.id, title, song.artistLine()?.discordText(), song.albumId?.takeIf(String::isNotBlank), song.album?.discordText())
}

/** Keep within Discord's text limits without cutting in the middle of a UTF-8 character. */
private fun String.discordText(): String? {
    val text = trim()
    if (text.isEmpty()) return null
    // Discord requires at least two characters. Keep one-character names visually unchanged.
    if (text.codePointCount(0, text.length) == 1) return text + "\u200b"
    val bytes = text.toByteArray(Charsets.UTF_8)
    var end = minOf(bytes.size, 128)
    while (end < bytes.size && (bytes[end].toInt() and 0xc0) == 0x80) end--
    return String(bytes, 0, end, Charsets.UTF_8)
}

private class DiscordRpc(
    private val pipe: DiscordPipe,
    private val wallTimeMs: () -> Long,
    private val monotonicTimeNanos: () -> Long,
) {
    private val header = ByteBuffer.allocate(8).order(LITTLE_ENDIAN)
    private var opcode = 0
    private var body: ByteBuffer? = null

    suspend fun share(
        player: StateFlow<PlayerState>,
        covers: LinkedHashMap<String, String>,
        artwork: suspend (String) -> String?,
    ) = coroutineScope {
        send(HANDSHAKE, JsonObject().apply {
            addProperty("v", 1)
            addProperty("client_id", PLATTER_APPLICATION_ID)
        })
        val ready = withTimeoutOrNull(3_000) {
            while (receiveEvent() != "READY") delay(50)
            true
        }
        if (ready != true) return@coroutineScope

        var published: Activity? = null
        var lastPositionMs: Long? = null
        var albumId: String? = null
        var cover: String? = null
        var coverLookup: Deferred<String?>? = null
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                receiveEvent()
                val playback = player.value
                val nowNanos = monotonicTimeNanos()
                val track = playback.discordTrack(nowNanos)
                if (track?.albumId != albumId) {
                    coverLookup?.cancel()
                    albumId = track?.albumId
                    cover = albumId?.let(covers::get)
                    coverLookup = albumId?.takeIf { cover == null }?.let { id -> async { artwork(id) } }
                }
                val lookup = coverLookup
                if (lookup != null && lookup.isCompleted) {
                    cover = lookup.await()
                    coverLookup = null
                    if (albumId != null && cover != null) {
                        covers[albumId] = cover
                        if (covers.size > 100) covers.remove(covers.keys.first())
                    }
                }
                val activity = track?.let {
                    val previous = published?.takeIf { it.track == track }?.timeline
                    val timeline = playback.timeline(wallTimeMs(), nowNanos, previous, lastPositionMs)
                    Activity(track, cover, timeline)
                }
                lastPositionMs = playback.positionMs
                if (activity != published) {
                    setActivity(activity)
                    published = activity
                }
                delay(500)
            }
        } finally {
            coverLookup?.cancel()
            if (published != null) runCatching { setActivity(null) }
        }
    }

    private fun PlayerState.timeline(nowMs: Long, nowNanos: Long, previous: Timeline?, lastPositionMs: Long?): Timeline? {
        if (durationMs <= 0) return null
        val sampledStartMs = nowMs - positionMs.coerceIn(0, durationMs)
        val reusable = previous?.takeIf { it.revision == timelineRevision && it.pausedAtNanos == pausedAtNanos }
        if (reusable != null) {
            // Discord advances the bar locally. During a pause, periodically return it to the track position.
            val keepAnchor = if (pausedAtNanos != null) {
                nowNanos - reusable.anchoredAtNanos < pausedTimelineRefreshNanos
            } else {
                positionMs == lastPositionMs || abs(sampledStartMs - reusable.startMs) < TIMELINE_DRIFT_MS
            }
            if (keepAnchor) return reusable.copy(endMs = reusable.startMs + durationMs)
        }
        return Timeline(sampledStartMs, sampledStartMs + durationMs, timelineRevision, pausedAtNanos, nowNanos)
    }

    private fun setActivity(presence: Activity?) {
        val activity = presence?.let { (track, cover, timeline) ->
            JsonObject().apply {
                addProperty("type", LISTENING)
                addProperty("details", track.title)
                track.artist?.let { addProperty("state", it) }
                if (timeline != null) add("timestamps", JsonObject().apply {
                    addProperty("start", timeline.startMs)
                    addProperty("end", timeline.endMs)
                })
                if (cover != null) add("assets", JsonObject().apply {
                    addProperty("large_image", cover)
                    track.album?.let { addProperty("large_text", it) }
                })
            }
        }
        send(FRAME, JsonObject().apply {
            addProperty("cmd", "SET_ACTIVITY")
            addProperty("nonce", UUID.randomUUID().toString())
            add("args", JsonObject().apply {
                addProperty("pid", ProcessHandle.current().pid())
                add("activity", activity ?: JsonNull.INSTANCE)
            })
        })
    }

    private fun receiveEvent(): String? {
        val payload = readFrame() ?: return null
        return when (opcode) {
            PING -> {
                send(PONG, payload)
                null
            }
            CLOSE -> throw IOException("Discord closed the pipe")
            FRAME -> {
                val json = try {
                    JsonParser.parseString(payload.toString(Charsets.UTF_8)) as? JsonObject
                } catch (e: JsonParseException) {
                    throw IOException("Invalid Discord frame", e)
                }
                val event = json?.get("evt")?.takeIf { it.isJsonPrimitive }?.asString
                if (event == "ERROR") throw IOException("Discord rejected the request")
                event
            }
            else -> null
        }
    }

    private fun readFrame(): ByteArray? {
        val payload = body ?: run {
            header.put(pipe.read(header.remaining()))
            if (header.hasRemaining()) return null
            header.flip()
            opcode = header.int
            val size = header.int
            header.clear()
            if (size !in 0..MAX_FRAME_SIZE) throw IOException("Invalid Discord frame length")
            ByteBuffer.allocate(size).also { body = it }
        }
        if (payload.hasRemaining()) payload.put(pipe.read(payload.remaining()))
        if (payload.hasRemaining()) return null
        body = null
        return payload.array()
    }

    private fun send(opcode: Int, json: JsonObject) = send(opcode, json.toString().toByteArray(Charsets.UTF_8))

    private fun send(opcode: Int, payload: ByteArray) {
        val frame = ByteBuffer.allocate(8 + payload.size).order(LITTLE_ENDIAN)
        frame.putInt(opcode).putInt(payload.size).put(payload)
        pipe.write(frame.array())
    }

    companion object {
        private const val PLATTER_APPLICATION_ID = "1575695830487138464"
        private const val HANDSHAKE = 0
        private const val FRAME = 1
        private const val CLOSE = 2
        private const val PING = 3
        private const val PONG = 4
        private const val LISTENING = 2
        private const val MAX_FRAME_SIZE = 64 * 1024
        private const val TIMELINE_DRIFT_MS = 1_500L
    }
}
