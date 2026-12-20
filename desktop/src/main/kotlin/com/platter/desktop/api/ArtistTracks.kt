package com.platter.desktop.api

import com.platter.search.ArtistRelease
import com.platter.search.ArtistTrack
import com.platter.search.loadArtistTracks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun SubsonicClient.allArtistTracks(id: String): Pair<Artist, List<Song>> = withContext(Dispatchers.IO) {
    val artist = artist(id)
    val name = artist.name.orEmpty().trim()
    val releases = artist.albums.orEmpty().mapNotNull { album ->
        val date = album.releaseDate ?: album.originalReleaseDate
        ArtistRelease(album.id ?: return@mapNotNull null, album.songCount,
            date?.year ?: album.year, date?.month, date?.day)
    }
    artist to loadArtistTracks<Song>(
        id, name, releases, ArtistCredit::isCollaboration,
        describe = { ArtistTrack(it, it.id, it.albumId, it.year, it.artistId, it.artistLine()) },
        search = { count, offset -> searchSongs(name, count, offset) },
        albumTracks = { album(it).songs.orEmpty() },
    )
}
