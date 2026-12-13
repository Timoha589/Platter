package com.platter.desktop.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val LocalSkeletonOpacity = compositionLocalOf<State<Float>?> { null }

/** One pulse and one accessible loading indicator per block of placeholders. */
@Composable
internal fun SkeletonGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalSkeletonOpacity.current != null) {
        Box(modifier) { content() }
        return
    }
    val opacity = if (!LocalPlaybackVisible.current) rememberUpdatedState(0.65f)
    else rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0.65f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "placeholder opacity",
    )
    Box(modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        CompositionLocalProvider(LocalSkeletonOpacity provides opacity, content = content)
    }
}

@Composable
internal fun SkeletonBlock(modifier: Modifier, shape: Shape = PlatterShapes.Card) {
    val opacity = LocalSkeletonOpacity.current
    Spacer(modifier.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawBehind { drawOutline(outline, PlatterColors.Iron, alpha = opacity?.value ?: 1f) }
    })
}

@Composable
internal fun SkeletonLine(modifier: Modifier, thickness: Dp = 8.dp) {
    SkeletonBlock(modifier.height(thickness), PlatterShapes.Pill)
}

@Composable
private fun SkeletonTextPair() {
    val typography = MaterialTheme.typography
    val titleHeight = with(LocalDensity.current) { typography.titleSmall.lineHeight.toDp() }
    val subtitleHeight = with(LocalDensity.current) { typography.bodySmall.lineHeight.toDp() }
    Box(Modifier.height(titleHeight), contentAlignment = Alignment.CenterStart) {
        SkeletonLine(Modifier.width(100.dp))
    }
    Box(Modifier.height(subtitleHeight), contentAlignment = Alignment.CenterStart) {
        SkeletonLine(Modifier.width(68.dp), 6.dp)
    }
}

@Composable
internal fun CardSkeleton(shape: Shape = PlatterShapes.Card) {
    val width = PlatterSpacing.CardCell - PlatterSpacing.Bleed
    Column(Modifier.width(width).padding(PlatterSpacing.Gap)) {
        SkeletonBlock(Modifier.fillMaxWidth().height(width - PlatterSpacing.Gap * 2), shape)
        Spacer(Modifier.height(PlatterSpacing.Gap))
        SkeletonTextPair()
    }
}

@Composable
internal fun SkeletonRail(count: Int = 20, card: @Composable () -> Unit = { CardSkeleton() }) {
    SkeletonGroup {
        LazyRow(contentPadding = PaddingValues(horizontal = PlatterSpacing.Bleed), userScrollEnabled = false) {
            items(count) { card() }
        }
    }
}

/** Matches the column count and leading inset of the adaptive album and artist grids. */
@Composable
internal fun SkeletonGrid(shape: Shape = PlatterShapes.Card, rows: Int = 3) {
    SkeletonGroup(Modifier.fillMaxWidth().clipToBounds()) {
        BoxWithConstraints(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) {
            val columns = (maxWidth / PlatterSpacing.CardCell).toInt().coerceAtLeast(1)
            Column {
                repeat(rows) {
                    Row {
                        repeat(columns) {
                            Box(Modifier.weight(1f).padding(start = PlatterSpacing.Bleed)) { CardSkeleton(shape) }
                        }
                    }
                }
            }
        }
    }
}

/** Track-shaped rows, also used by episode lists and the sidebar playlists. */
@Composable
internal fun SkeletonTracks(
    count: Int = 5,
    modifier: Modifier = Modifier.padding(horizontal = PlatterSpacing.Gutter),
    rowHeight: Dp = PlatterSpacing.TrackRowHeight,
    coverSize: Dp? = PlatterSpacing.TrackCover,
    numbered: Boolean = true,
    trailing: Boolean = true,
    coverShape: Shape = PlatterShapes.Card,
    showAlbum: Boolean = false,
) {
    Column(modifier.fillMaxWidth().clipToBounds().wrapContentHeight(Alignment.Top, unbounded = true)) {
        repeat(count) {
            Row(Modifier.fillMaxWidth().height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
                if (numbered) {
                    Box(Modifier.width(32.dp), contentAlignment = Alignment.CenterStart) { SkeletonLine(Modifier.width(10.dp), 6.dp) }
                }
                if (coverSize != null) {
                    SkeletonBlock(Modifier.size(coverSize), coverShape)
                    Spacer(Modifier.width(PlatterSpacing.Gap))
                }
                Column(Modifier.weight(if (showAlbum) TABLE_TITLE_WEIGHT else 1f)) { SkeletonTextPair() }
                if (showAlbum) {
                    Box(Modifier.weight(1f).padding(horizontal = 16.dp)) { SkeletonLine(Modifier.width(96.dp), 6.dp) }
                    Spacer(Modifier.width(94.dp))
                }
                if (trailing) SkeletonLine(Modifier.padding(start = PlatterSpacing.Gap).width(30.dp), 6.dp)
            }
        }
    }
}

@Composable
internal fun TrackSectionSkeleton(title: String, count: Int) {
    Column {
        SectionHeader(title, Modifier.padding(horizontal = PlatterSpacing.Gutter))
        SkeletonGroup { SkeletonTracks(count, numbered = false) }
    }
}

/** The cover and controls are kept in the same positions as on the loaded details page. */
@Composable
internal fun DetailSkeleton(
    coverSize: Dp,
    coverShape: Shape = PlatterShapes.Card,
    cover: @Composable () -> Unit = { SkeletonBlock(Modifier.size(coverSize), coverShape) },
    largeTitle: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {
        SkeletonBlock(Modifier.size(56.dp), CircleShape)
        SkeletonBlock(Modifier.size(76.dp, 34.dp), PlatterShapes.Pill)
    },
    content: @Composable () -> Unit,
) {
    SkeletonGroup(Modifier.fillMaxWidth()) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(
                    start = PlatterSpacing.Gutter, end = PlatterSpacing.Gutter,
                    top = if (largeTitle) 48.dp else 24.dp, bottom = if (largeTitle) 0.dp else 24.dp,
                ),
                verticalAlignment = Alignment.Bottom,
            ) {
                cover()
                Spacer(Modifier.width(24.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SkeletonLine(Modifier.width(52.dp), 6.dp)
                    SkeletonLine(Modifier.widthIn(max = if (largeTitle) 320.dp else 220.dp).fillMaxWidth(), if (largeTitle) 42.dp else 20.dp)
                    SkeletonLine(Modifier.width(128.dp))
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = PlatterSpacing.Gutter, vertical = if (largeTitle) 24.dp else 8.dp),
                horizontalArrangement = Arrangement.spacedBy(if (largeTitle) 24.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
            content()
        }
    }
}

@Composable
internal fun PlaylistSkeleton(cover: @Composable () -> Unit = { SkeletonBlock(Modifier.size(232.dp)) }) {
    DetailSkeleton(
        coverSize = 232.dp, cover = cover, largeTitle = true,
        actions = {
            SkeletonBlock(Modifier.size(56.dp), CircleShape)
            repeat(2) { SkeletonBlock(Modifier.size(32.dp), CircleShape) }
            SkeletonBlock(Modifier.size(20.dp), CircleShape)
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val showAlbum = maxWidth >= TABLE_ALBUM_MIN_WIDTH
            Column {
                TrackTableHeader(showAlbum)
                Spacer(Modifier.height(8.dp))
                SkeletonTracks(showAlbum = showAlbum)
            }
        }
    }
}
