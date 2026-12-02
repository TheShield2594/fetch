package com.fetch.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.fetch.tv.R

/** The IMDb logo that labels an IMDb rating. */
@Composable
fun ImdbRatingSourceLabel(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.cd_imdb)
    val context = LocalContext.current
    val model = remember(context) {
        ImageRequest.Builder(context)
            .data(R.raw.imdb_logo_2016)
            .build()
    }
    AsyncImage(
        model = model,
        contentDescription = label,
        modifier = modifier,
        contentScale = ContentScale.Fit
    )
}
