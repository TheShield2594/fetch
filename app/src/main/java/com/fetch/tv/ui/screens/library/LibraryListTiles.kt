package com.fetch.tv.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.fetch.tv.R
import com.fetch.tv.domain.model.localizedTitle
import com.fetch.tv.ui.components.FetchMediaCard
import com.fetch.tv.ui.components.PosterCardStyle
import com.fetch.tv.ui.components.browseGridItemMotion
import com.fetch.tv.ui.theme.FetchTheme

/** Focus key of a list tile, apart from the cards' "type:id" and the activity keys. */
internal fun listTileFocusKey(tile: LibraryListTile) = "list:${tile.list.key}"

/** How many grid columns a list tile spans: wide enough for its three posters side by side. */
private const val LIST_TILE_SPAN = 2

/**
 * The Lists tab's tiles: every list the source has besides the watchlist (which has its own tab),
 * so the lists are in view rather than behind a picker. OK opens one in place; Back comes back.
 */
internal fun LazyGridScope.libraryListTilesContent(
    tiles: List<LibraryListTile>,
    posterCardStyle: PosterCardStyle,
    focusRequesterFor: (String) -> FocusRequester?,
    onFocused: (key: String) -> Unit,
    onOpen: (LibraryListTile) -> Unit,
    cardModifier: Modifier = Modifier
) {
    items(
        count = tiles.size,
        key = { listTileFocusKey(tiles[it]) },
        span = { GridItemSpan(minOf(LIST_TILE_SPAN, maxLineSpan)) },
        contentType = { "list-tile" }
    ) { index ->
        val tile = tiles[index]
        val key = listTileFocusKey(tile)
        LibraryListTileCard(
            tile = tile,
            posterCardStyle = posterCardStyle,
            onClick = { onOpen(tile) },
            modifier = browseGridItemMotion()
                .then(cardModifier)
                .then(focusRequesterFor(key)?.let { Modifier.focusRequester(it) } ?: Modifier)
                .onFocusChanged { if (it.isFocused) onFocused(key) }
        )
    }
}

@Composable
internal fun LibraryListTileCard(
    tile: LibraryListTile,
    posterCardStyle: PosterCardStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val title = tile.list.localizedTitle()
    val countText = pluralStringResource(R.plurals.library_title_count, tile.count, tile.count)
    val shape = RoundedCornerShape(posterCardStyle.cornerRadius)
    FetchMediaCard(
        onClick = onClick,
        shape = shape,
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$title, $countText" }
    ) {
        // Three of the list's latest posters side by side, so a list reads at a glance; a list
        // without posters yet shows its icon instead.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FetchTheme.spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
        ) {
            repeat(LIST_TILE_POSTERS_SHOWN) { slot ->
                val poster = tile.posters.getOrNull(slot)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(FetchTheme.radii.sm))
                        .background(FetchTheme.colors.BackgroundElevated),
                    contentAlignment = Alignment.Center
                ) {
                    if (poster != null) {
                        AsyncImage(
                            model = poster,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (slot == 0 && tile.posters.isEmpty()) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                            contentDescription = null,
                            tint = FetchTheme.colors.TextSecondary,
                            modifier = Modifier.size(FetchTheme.sizes.icons.md)
                        )
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = FetchTheme.spacing.md, end = FetchTheme.spacing.md, bottom = FetchTheme.spacing.md)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = FetchTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = countText,
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextSecondary,
                maxLines = 1
            )
        }
    }
}

private const val LIST_TILE_POSTERS_SHOWN = 3
