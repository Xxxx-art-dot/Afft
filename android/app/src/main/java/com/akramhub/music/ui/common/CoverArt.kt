package com.akramhub.music.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest

fun interface CoverArtUrlResolver {
    suspend fun resolve(coverArtId: String?, sizePx: Int?): String?
}

@Suppress("ktlint:standard:property-naming")
val LocalCoverArtUrlResolver = compositionLocalOf { CoverArtUrlResolver { _, _ -> null } }

private const val DEFAULT_COVER_SIZE_PX = 300

@Composable
fun CoverArt(
    coverArtId: String?,
    fallbackText: String,
    modifier: Modifier = Modifier,
    sizePx: Int = DEFAULT_COVER_SIZE_PX
) {
    val resolver = LocalCoverArtUrlResolver.current
    val url by produceState<String?>(initialValue = null, coverArtId, sizePx, resolver) {
        value = if (coverArtId.isNullOrBlank()) null else resolver.resolve(coverArtId, sizePx)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = placeholderInitial(fallbackText),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
        val resolvedUrl = url
        if (resolvedUrl != null) {
            val cacheKey = "cover:$coverArtId:$sizePx"
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(resolvedUrl)
                    .memoryCacheKey(cacheKey)
                    .diskCacheKey(cacheKey)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
