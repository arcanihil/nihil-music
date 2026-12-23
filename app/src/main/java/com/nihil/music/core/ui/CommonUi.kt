package com.nihil.music.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystDeep
import com.nihil.music.core.theme.ArcaneSurfaceElevated
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.MistLavender
import java.util.Locale

@Composable
fun TrackCoverArt(
    coverUri: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    iconSize: Dp = 24.dp,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(ArcaneSurfaceElevated, ArcaneAmethystDeep.copy(alpha = 0.65f)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!coverUri.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = coverUri,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                error = { DefaultCoverRune(iconSize) },
                loading = { DefaultCoverRune(iconSize) },
            )
        } else {
            DefaultCoverRune(iconSize)
        }
    }
}

@Composable
private fun DefaultCoverRune(iconSize: Dp) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ArcaneAmethyst.copy(alpha = 0.35f), Color.Transparent),
                    radius = w * 0.65f,
                ),
            )
            val diamond = Path().apply {
                moveTo(w / 2f, h * 0.16f)
                lineTo(w * 0.84f, h / 2f)
                lineTo(w / 2f, h * 0.84f)
                lineTo(w * 0.16f, h / 2f)
                close()
            }
            drawPath(
                path = diamond,
                color = AstralCyan.copy(alpha = 0.18f),
            )
        }
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = CelestialGold.copy(alpha = 0.9f),
            modifier = Modifier.size(iconSize),
        )
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }
}

fun formatListeningDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    return when {
        hours > 0L && mins > 0L -> "$hours ч $mins мин"
        hours > 0L -> "$hours ч"
        mins > 0L -> "$mins мин"
        totalSec > 0L -> "$totalSec сек"
        else -> "0 мин"
    }
}

fun sourceBadgeLabel(sourceType: String): Pair<String, Color>? = when (sourceType) {
    TrackEntity.SOURCE_YOUTUBE -> "YT" to Color(0xFFFF6B81)
    TrackEntity.SOURCE_VK -> "VK" to Color(0xFF60A5FA)
    TrackEntity.SOURCE_DIRECT -> "URL" to AstralCyan
    TrackEntity.SOURCE_OTHER -> "WEB" to MistLavender
    else -> null
}
