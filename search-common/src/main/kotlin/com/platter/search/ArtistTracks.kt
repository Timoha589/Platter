package com.platter.search

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal class ArtistRelease(
    val id: String,
    val count: Int?,
    val year: Int?,
    val month: Int?,
    val day: Int?,
)

internal data class ArtistTrack<T>(
    val song: T,
    val id: String?,
    val albumId: String?,
    val year: Int?,
    val artistId: String?,
    val credit: String?,
)

/** Search includes guest appearances filed under other artists. Album listings fill gaps in the index. */
internal suspend fun <T> loadArtistTracks(
    artistId: String?,
    name: String,
    releases: List<ArtistRelease>,
    isCollaboration: (String?, String) -> Boolean,
    describe: (T) -> ArtistTrack<T>,
    search: suspend (count: Int, offset: Int) -> List<T>,
    albumTracks: suspend (String) -> List<T>,
): List<T> = coroutineScope {
    val albums = releases.associateBy { it.id }
    val tracks = linkedMapOf<String, ArtistTrack<T>>()
    fun collect(track: ArtistTrack<T>, sourceAlbum: String? = null) {
        val id = track.id?.takeIf { it.isNotBlank() } ?: return
        val credit = track.credit?.trim()
        val own = artistId != null && track.artistId == artistId
        val named = name.isNotEmpty() && (credit.equals(name, ignoreCase = true) || isCollaboration(credit, name))
        val uncredited = sourceAlbum != null && credit.isNullOrEmpty() && track.artistId.isNullOrEmpty()
        if (own || named || uncredited) {
            if (sourceAlbum != null && track.albumId == null) {
                tracks[id] = track.copy(albumId = sourceAlbum)
            } else {
                tracks.putIfAbsent(id, track)
            }
        }
    }

    // Servers can cap the page size or ignore offset. Advance by what actually arrived.
    val seen = hashSetOf<String>()
    var offset = 0
    while (name.isNotBlank()) {
        val page = search(500, offset)
        val before = seen.size
        for (song in page) {
            val track = describe(song)
            if (track.id != null && seen.add(track.id)) collect(track)
        }
        if (seen.size == before) break
        offset += page.size
    }

    val counts = tracks.values.groupingBy { it.albumId }.eachCount()
    val missing = albums.values.filter { (counts[it.id] ?: 0) < (it.count ?: 0).coerceAtLeast(1) }
    for (batch in missing.chunked(4)) {
        batch.map { album -> async { album.id to albumTracks(album.id) } }.awaitAll().forEach { (id, songs) ->
            songs.forEach { collect(describe(it), id) }
        }
    }

    // Prefer the track year on compilations. Never treat a server import time as a release date.
    tracks.values.sortedByDescending { track ->
        val album = albums[track.albumId]
        val year = track.year?.takeIf { it > 0 } ?: album?.year ?: 0
        val month = if (album?.year == year) album.month ?: 0 else 0
        val day = if (month > 0) album?.day ?: 0 else 0
        year * 10000 + month * 100 + day
    }.map { it.song }
}
