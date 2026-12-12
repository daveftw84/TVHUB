package com.example.tvhub

import android.app.UiModeManager
import androidx.compose.animation.core.animateFloatAsState
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

val ButtonShape = RoundedCornerShape(50)

/** True on Android TV / Fire TV, where the app is driven by a remote instead of touch. */
@Composable
fun rememberIsTv(): Boolean {
    val ctx = LocalContext.current
    return remember {
        val ui = ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
}

/** Wide layouts (TVs, tablets, phones in landscape) put lists beside the video. */
@Composable
fun rememberIsWide(): Boolean = LocalConfiguration.current.screenWidthDp >= 600

/**
 * Draws a white outline while the element has focus, so remote-control users can see
 * where they are. Apply it before the click modifier (or pass it to Button/Card).
 */
@Composable
fun Modifier.focusRing(shape: Shape = RoundedCornerShape(8.dp), focusScale: Float = 1f): Modifier {
    var focused by remember { mutableStateOf(false) }
    // One 0..1 value drives the zoom, the outline and the glow, so focus glides instead of snapping. It's only read
    // while drawing (never while composing), so the card itself isn't rebuilt on every frame of the animation.
    val t = animateFloatAsState(if (focused) 1f else 0f,
        androidx.compose.animation.core.spring(dampingRatio = 0.85f, stiffness = 900f), label = "focus")
    return this
        .onFocusChanged { if (focused != it.hasFocus) focused = it.hasFocus }
        .zIndex(if (focused) 1f else 0f)
        .graphicsLayer {
            val v = t.value
            val sc = 1f + (focusScale - 1f) * v
            scaleX = sc; scaleY = sc
            // Cards (the ones that zoom) lift off the page with a soft light glow.
            if (focusScale > 1f && v > 0.01f) {
                this.shape = shape; clip = false
                shadowElevation = 14.dp.toPx() * v
                ambientShadowColor = Color.White; spotShadowColor = Color.White
            }
        }
        .drawWithContent {
            drawContent()
            val v = t.value
            if (v > 0.01f) {
                val w = 3.dp.toPx()
                val outline = shape.createOutline(androidx.compose.ui.geometry.Size(size.width - w, size.height - w), layoutDirection, this)
                translate(w / 2f, w / 2f) {
                    drawOutline(outline, Color.White.copy(alpha = v.coerceIn(0f, 1f)), style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                }
            }
        }
}

/** A tappable, focusable list row. Long-press (or hold OK) triggers [onLongClick]. */
@Composable
fun ListRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier
            .fillMaxWidth()
            .focusRing(shape)
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
