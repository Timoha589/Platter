package com.cappielloantonio.tempo.repository

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cappielloantonio.tempo.App
import com.cappielloantonio.tempo.helper.ArtistCredit
import com.cappielloantonio.tempo.subsonic.base.ApiResponse
import com.cappielloantonio.tempo.subsonic.models.ArtistID3
import com.cappielloantonio.tempo.subsonic.models.Child
import com.cappielloantonio.tempo.subsonic.utils.ResponseUtil
import com.platter.search.ArtistRelease
import com.platter.search.ArtistTrack
import com.platter.search.loadArtistTracks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import retrofit2.Call
import retrofit2.awaitResponse
import java.io.IOException

object ArtistTracks {
    @JvmStatic
    fun load(owner: ViewModel, artist: ArtistID3): MutableLiveData<List<Child>?> {
        val result = MutableLiveData<List<Child>?>()
        val client = App.getSubsonicClientInstance(false)
        owner.viewModelScope.launch(Dispatchers.IO) {
            try {
                val browsing = client.browsingClient
                val name = artist.name.orEmpty().trim()
                val albums = artist.id?.let { browsing.getArtist(it).payload().artist?.albums }.orEmpty()
                val releases = albums.mapNotNull { album ->
                    val date = album.releaseDate ?: album.originalReleaseDate
                    ArtistRelease(album.id ?: return@mapNotNull null, album.songCount,
                        date?.year ?: album.year, date?.month, date?.day)
                }
                val tracks = loadArtistTracks<Child>(
                    artist.id, name, releases, ArtistCredit::isCollaboration,
                    describe = { ArtistTrack(it, it.id, it.albumId, it.year, it.artistId, it.artistLine()) },
                    search = { count, offset ->
                        client.searchingClient.searchSongs(name, count, offset).payload().searchResult3?.songs.orEmpty()
                    },
                    albumTracks = { browsing.getAlbum(it).payload().album?.songs.orEmpty() },
                )
                result.postValue(tracks)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result.postValue(null)
            }
        }
        return result
    }

    private suspend fun Call<ApiResponse>.payload() = ResponseUtil.body(awaitResponse())
        ?: throw IOException("Artist tracks unavailable")
}
