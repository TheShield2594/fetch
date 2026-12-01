package com.fetch.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.fetch.tv.ui.theme.FetchPrimitives
import com.fetch.tv.ui.theme.MIN_LARGE_TEXT_CONTRAST
import com.fetch.tv.ui.theme.MIN_TEXT_CONTRAST
import com.fetch.tv.ui.theme.readableContentOn

@Composable
fun ProfileAvatarCircle(
    name: String,
    colorHex: String,
    modifier: Modifier = Modifier,
    size: Dp = 80.dp,
    isSelected: Boolean = false,
    avatarImageUrl: String? = null,
    imageCrossfade: Boolean = true
) {
    val avatarColor = runCatching { Color(colorHex.toColorInt()) }
        .getOrDefault(FetchPrimitives.profileNeutral)
    val initial = remember(name) { profileInitial(name) }
    val fontSize = (size.value * 0.4f).sp
    // The bold initial counts as large text from about 18.7sp.
    val initialColor = remember(avatarColor, fontSize) {
        readableContentOn(
            avatarColor,
            if (fontSize.value >= 18.7f) MIN_LARGE_TEXT_CONTRAST else MIN_TEXT_CONTRAST
        )
    }
    val context = LocalContext.current
    val imageRequest = remember(context, avatarImageUrl, imageCrossfade) {
        avatarImageUrl?.let {
            ImageRequest.Builder(context)
                .data(it)
                .crossfade(imageCrossfade)
                .build()
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(avatarColor, CircleShape)
            .then(
                if (isSelected) {
                    Modifier.border(3.dp, Color.White, CircleShape)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = name,
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = initial,
                color = initialColor,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** The first character a person sees in [name], kept whole for emoji and other multi-char symbols. */
internal fun profileInitial(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "?"
    val iterator = java.text.BreakIterator.getCharacterInstance().apply { setText(trimmed) }
    return trimmed.substring(0, iterator.next()).uppercase()
}
