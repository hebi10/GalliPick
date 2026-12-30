package com.hebi.gallipick.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon as NativeIcon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.hebi.gallipick.R

internal enum class GalliScene {
    ORGANIZE, SEARCH, PROTECT, COMPLETE, EMPTY, ERROR, BACKUP, WELCOME,
}

@Composable
internal fun GalliIllustration(scene: GalliScene, modifier: Modifier = Modifier) {
    val art = when (scene) {
        GalliScene.WELCOME -> R.drawable.gp_bamkong_hero
        GalliScene.COMPLETE -> R.drawable.gp_bamkong_finish
        else -> R.drawable.gp_bamkong_hdr
    }
    val painter = painterResource(art)
    Box(modifier, propagateMinConstraints = true) {
        // Outline the transparent silhouette, leaving the eyes and star unchanged.
        if (IsGalliDark) {
            val tint = ColorFilter.tint(Color(0xFFFFF4DB))
            for ((x, y) in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
                Image(painter, null, Modifier.matchParentSize().offset(x.dp, y.dp),
                    contentScale = ContentScale.Fit, colorFilter = tint)
            }
        }
        Image(painter, null, contentScale = ContentScale.Fit)
    }
}

@Composable
internal fun GalliBrandMark(modifier: Modifier = Modifier) {
    GalliIllustration(GalliScene.ORGANIZE, modifier)
}

@Composable
internal fun GalliMascot(modifier: Modifier = Modifier) = GalliBrandMark(modifier)

// Call sites use Material Outlined vectors for navigation and actions.
// Mascot illustrations and 10-B home shortcuts remain separate assets.
@Composable
internal fun GalliNavigationIcon(icon: ImageVector, modifier: Modifier = Modifier, selected: Boolean = false) {
    NativeIcon(
        imageVector = icon,
        contentDescription = null,
        modifier = modifier,
        tint = if (selected) Primary else Muted,
    )
}

@Composable
internal fun GalliIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = Ink,
) {
    NativeIcon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint,
    )
}
