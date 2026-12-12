package com.valoser.futacha.shared.ui.toshiaki

import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.imageResource
import java.util.concurrent.ConcurrentHashMap

/**
 * Painters for the small bundled pictures that every row draws (the reply mark,
 * the board icon, "no thumbnail"). Compose Multiplatform kept one decoded copy
 * for the whole app; Android's painterResource reads the resource again for each
 * row. These keep one copy per picture and night mode, so the rows look the same
 * and only the work is shared.
 */
private object ToshiakiPainterCache {
    /** Audit 29: the density is in the key, so a density change (another display, a display-size setting) decodes again. */
    data class Key(val id: Int, val night: Int, val densityDpi: Int)
    val vectors = ConcurrentHashMap<Key, ImageVector>()
    val bitmaps = ConcurrentHashMap<Key, ImageBitmap>()
}

@Composable
internal fun toshiakiVectorPainter(@DrawableRes id: Int): Painter {
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val night = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    val density = configuration.densityDpi
    val vector = remember(id, night, density, resources) {
        ToshiakiPainterCache.vectors.getOrPut(ToshiakiPainterCache.Key(id, night, density)) {
            ImageVector.vectorResource(context.theme, resources, id)
        }
    }
    return rememberVectorPainter(vector)
}

@Composable
internal fun toshiakiBitmapPainter(@DrawableRes id: Int): Painter {
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val night = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    val density = configuration.densityDpi
    return remember(id, night, density, resources) {
        BitmapPainter(
            ToshiakiPainterCache.bitmaps.getOrPut(ToshiakiPainterCache.Key(id, night, density)) {
                ImageBitmap.imageResource(resources, id)
            }
        )
    }
}

/** [toshiakiVectorPainter] or [toshiakiBitmapPainter], chosen by the resource file (".xml" is a vector). */
@Composable
internal fun toshiakiResourcePainter(@DrawableRes id: Int): Painter {
    val resources = LocalResources.current
    val isVector = remember(id, resources) {
        val value = android.util.TypedValue()
        resources.getValue(id, value, true)
        value.string?.endsWith(".xml") == true
    }
    return if (isVector) toshiakiVectorPainter(id) else toshiakiBitmapPainter(id)
}
