package com.platter.desktop.ui.screens

import com.platter.desktop.ui.rememberPageScrollState
import com.platter.desktop.i18n.t
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.platter.desktop.AppController
import com.platter.desktop.Screen
import com.platter.desktop.api.Song
import com.platter.desktop.api.SubsonicClient
import com.platter.desktop.deemix.DeezerHits
import com.platter.desktop.search.RankedResults
import com.platter.search.TrackSearch
import com.platter.desktop.ui.AlbumCard
import com.platter.desktop.ui.ArtistCard
import com.platter.desktop.ui.CardSkeleton
import com.platter.desktop.ui.Chip
import com.platter.desktop.ui.Cover
import com.platter.desktop.ui.LoadView
import com.platter.desktop.ui.Load
import com.platter.desktop.ui.Loader
import com.platter.desktop.ui.PlatterColors
import com.platter.desktop.ui.PlatterShapes
import com.platter.desktop.ui.PlatterSpacing
import com.platter.desktop.ui.Rail
import com.platter.desktop.ui.SectionHeader
import com.platter.desktop.ui.SkeletonBlock
import com.platter.desktop.ui.SkeletonGroup
import com.platter.desktop.ui.SkeletonLine
import com.platter.desktop.ui.SkeletonRail
import com.platter.desktop.ui.SkeletonTracks
import com.platter.desktop.ui.TrackRow
import com.platter.desktop.ui.TrackSectionSkeleton
import com.platter.desktop.ui.rememberLoader
import com.platter.desktop.wave.WaveLyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** How many songs sit beside the top result before "Show all". */
private const val SONGS_AT_FIRST = 4
private const val SEARCH_TYPING_PAUSE_MS = 250L

@Composable
fun SearchScreen(app: AppController) {
    val client = app.client ?: return
    val typed = app.searchQuery.trim()
    val revision = app.trackIndexRevision
    var settledQuery by remember(client) { mutableStateOf(typed) }
    var preview by remember(client, typed, revision) { mutableStateOf<RankedResults?>(null) }
    LaunchedEffect(client, typed) {
        delay(SEARCH_TYPING_PAUSE_MS)
        settledQuery = typed
    }
    LaunchedEffect(client, typed, revision) {
        if (typed.isNotEmpty() && typed != settledQuery) preview = app.previewSearch(typed)
    }
    // Names and starred ids are fetched ahead, so the first keystrokes do not wait for them.
    LaunchedEffect(client) { app.prepareSearch() }
    // Opening a result is acting on the search, which is what makes it worth remembering.
    DisposableEffect(Unit) {
        onDispose { if (app.screen is Screen.Album || app.screen is Screen.Artist) app.commitSearch(app.searchQuery) }
    }

    val query = if (typed.isEmpty() || preview != null) typed else settledQuery
    if (query.isEmpty()) {
        Recent(app)
        return
    }
    key(client, query) { SearchResults(app, client, query, preview, fetch = query == settledQuery) }
}

@Composable
private fun SearchResults(app: AppController, client: SubsonicClient, query: String, preview: RankedResults?, fetch: Boolean) {
    val singleCharacter = remember(query) { TrackSearch(query).isSingleCharacter }

    val searchKey = Triple(client, query, app.trackIndexRevision)
    var cached by remember(searchKey) { mutableStateOf<RankedResults?>(null) }
    val loader = if (fetch) rememberLoader(searchKey) { app.search(query) { cached = it } } else null
    val partial = cached ?: preview
    val visible = if (partial != null && loader?.state !is Load.Ready) {
        Loader(Load.Ready(partial), loader?.retry ?: {})
    } else checkNotNull(loader)
    val currentTrack = remember(app.player) { app.player.state.map { it.current?.id }.distinctUntilChanged() }
    val currentId by currentTrack.collectAsState(app.player.state.value.current?.id)

    val lyrics: Load<WaveLyrics?> = if (fetch && !singleCharacter && app.waveAvailable) {
        rememberLoader(query) { app.searchLyrics(query) }.state
    } else Load.Ready(null)
    val lyricHits = (lyrics as? Load.Ready)?.value
    val lyricMatches = lyricHits?.results.orEmpty().filter { it.song?.id != null }

    var deezerStarted by remember { mutableStateOf(false) }
    val external: Load<DeezerHits?> = if (fetch && !singleCharacter) {
        rememberLoader(query) { app.deezerSearch(query) { deezerStarted = true } }.state
    } else Load.Ready(null)
    val deezer = (external as? Load.Ready)?.value
    val deezerLoading = external is Load.Loading &&
        (deezerStarted || app.deemixUsage != null || !app.deemixUrl.isNullOrBlank())

    LoadView(visible, loading = { SearchSkeleton() }) { result ->
        if (result.isEmpty && lyricMatches.isEmpty() && deezer?.isEmpty != false &&
            lyrics !is Load.Loading && !deezerLoading && lyricHits?.indexing != true
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t("No results found for “%s”", query), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(t("Check the spelling, or try a different word."), style = MaterialTheme.typography.bodyMedium, color = PlatterColors.Mist)
            }
            return@LoadView
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberPageScrollState("results")).padding(bottom = PlatterSpacing.Section)) {
            TopAndSongs(app, result, currentId, query)

            if (lyrics is Load.Loading) {
                TrackSectionSkeleton(t("In lyrics"), 3)
            } else if (lyricMatches.isNotEmpty()) {
                SectionHeader(t("In lyrics"), Modifier.padding(horizontal = PlatterSpacing.Gutter))
                Column(Modifier.padding(horizontal = PlatterSpacing.Bleed)) {
                    val songsFound = lyricMatches.mapNotNull { it.song }
                    lyricMatches.forEachIndexed { i, match ->
                        val song = match.song ?: return@forEachIndexed
                        TrackRow(
                            app, song, "${i + 1}",
                            isCurrent = song.id == currentId,
                            onPlay = { app.commitSearch(query); app.player.play(songsFound, songsFound.indexOf(song)) },
                            detail = listOfNotNull(song.artistLine(), match.snippet?.takeIf { it.isNotBlank() }).joinToString(" · "),
                            coverArtId = song.coverArtId,
                        )
                    }
                }
            } else if (lyricHits?.indexing == true) {
                Text(
                    t("Reading your library's lyrics, matches by words will appear here"),
                    style = MaterialTheme.typography.bodySmall,
                    color = PlatterColors.Mist,
                    modifier = Modifier.padding(horizontal = PlatterSpacing.Gutter, vertical = 8.dp),
                )
            }
            Rail(t("Artists"), result.artists) { ArtistCard(app, it) }
            Rail(t("Albums"), result.albums) { AlbumCard(app, it) }
            if (deezerLoading) DeezerSearchSkeleton()
            else deezer?.takeIf { !it.isEmpty }?.let { DeezerSection(app, it) }
        }
    }
}

@Composable
private fun SearchSkeleton() {
    SkeletonGroup(Modifier.fillMaxWidth().padding(horizontal = PlatterSpacing.Gutter)) {
        Row(horizontalArrangement = Arrangement.spacedBy(PlatterSpacing.Bleed)) {
            TopResultSkeleton(Modifier.width(360.dp))
            Column(Modifier.weight(1f).padding(horizontal = PlatterSpacing.Bleed)) {
                SectionHeader(t("Songs"))
                SkeletonTracks(SONGS_AT_FIRST, modifier = Modifier, numbered = false)
            }
        }
    }
}

@Composable
private fun TopResultSkeleton(modifier: Modifier) {
    Column(modifier) {
        SectionHeader(t("Top result"))
        Column(Modifier.fillMaxWidth().background(PlatterColors.Graphite, PlatterShapes.Card).padding(20.dp)) {
            SkeletonBlock(Modifier.size(92.dp))
            Spacer(Modifier.height(20.dp))
            SkeletonLine(Modifier.fillMaxWidth(0.65f), 20.dp)
            Spacer(Modifier.height(12.dp))
            Box(Modifier.height(24.dp), contentAlignment = Alignment.CenterStart) {
                SkeletonLine(Modifier.fillMaxWidth(0.36f))
            }
        }
    }
}

@Composable
private fun DeezerSearchSkeleton() {
    Column {
        SectionHeader(t("Get from Deezer"), Modifier.padding(horizontal = PlatterSpacing.Gutter))
        SkeletonGroup {
            Column {
                SkeletonRail { CardSkeleton(CircleShape) }
                SkeletonTracks(3, numbered = false)
            }
        }
    }
}

/** The best hit as a card, with the best songs beside it; songs alone when nothing matched well enough to lead. */
@Composable
private fun TopAndSongs(app: AppController, result: RankedResults, currentId: String?, query: String) {
    val songs = result.songs
    var all by remember(query) { mutableStateOf(false) }
    val shown = if (all) songs else songs.take(SONGS_AT_FIRST)

    val play: (Int) -> Unit = { i -> app.commitSearch(query); app.player.play(songs, i) }
    val songRows: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            SectionHeader(t("Songs"), Modifier.padding(horizontal = PlatterSpacing.Bleed))
            shown.forEachIndexed { i, song ->
                TrackRow(app, song, "${i + 1}", isCurrent = song.id != null && song.id == currentId, onPlay = { play(i) }, coverArtId = song.coverArtId)
            }
            if (songs.size > SONGS_AT_FIRST) {
                Row(Modifier.padding(top = 8.dp, start = 12.dp)) { Chip(if (all) t("Show fewer") else t("Show all %d", songs.size), false) { all = !all } }
            }
        }
    }

    val top = result.top
    if (top == null) {
        if (songs.isNotEmpty()) songRows(Modifier.padding(horizontal = PlatterSpacing.Bleed))
        return
    }
    Row(Modifier.padding(horizontal = PlatterSpacing.Gutter)) {
        Column(Modifier.width(360.dp)) {
            SectionHeader(t("Top result"))
            TopCard(app, top, onOpen = {
                when (top) {
                    is RankedResults.Top.OfArtist -> top.artist.id?.let { app.navigate(Screen.Artist(it)) }
                    is RankedResults.Top.OfAlbum -> top.album.id?.let { app.navigate(Screen.Album(it)) }
                    // Inside the queue the songs list would have built, so playing from the card and from the list agree.
                    is RankedResults.Top.OfSong -> play(songs.indexOfFirst { it.id == top.song.id }.coerceAtLeast(0))
                }
            })
        }
        Spacer(Modifier.width(PlatterSpacing.Bleed))
        if (songs.isNotEmpty()) songRows(Modifier.weight(1f))
    }
}

@Composable
private fun TopCard(app: AppController, top: RankedResults.Top, onOpen: () -> Unit) {
    val role = when (top) {
        is RankedResults.Top.OfArtist -> t("Artist")
        is RankedResults.Top.OfAlbum -> t("Album")
        is RankedResults.Top.OfSong -> t("Song")
    }
    Column(
        Modifier.fillMaxWidth().clip(PlatterShapes.Card).background(PlatterColors.Graphite).clickable(onClick = onOpen).padding(20.dp),
    ) {
        // An artist is a circle; an album or a song a rounded square.
        Cover(app, top.coverArtId, 92.dp, if (top is RankedResults.Top.OfArtist) CircleShape else PlatterShapes.Card)
        Spacer(Modifier.height(20.dp))
        Text(top.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            top.subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = PlatterColors.Mist, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                role,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(PlatterShapes.Pill).background(PlatterColors.Black).padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

/** Before anything is typed: the searches worth repeating. */
@Composable
private fun Recent(app: AppController) {
    if (app.recentSearches.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                t("Search for songs, albums and artists"),
                style = MaterialTheme.typography.bodyMedium,
                color = PlatterColors.Mist,
            )
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberPageScrollState("recent")).padding(horizontal = PlatterSpacing.Bleed)) {
        SectionHeader(t("Recent searches"), Modifier.padding(horizontal = PlatterSpacing.Bleed))
        app.recentSearches.forEach { recent ->
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(PlatterShapes.Card).clickable { app.searchQuery = recent }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.History, null, tint = PlatterColors.Mist, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(16.dp))
                Text(recent, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(
                    Icons.Outlined.Close, t("Forget “%s”", recent),
                    tint = PlatterColors.Mist,
                    modifier = Modifier.size(24.dp).clip(CircleShape).clickable { app.forgetSearch(recent) }.padding(4.dp),
                )
            }
        }
    }
}
