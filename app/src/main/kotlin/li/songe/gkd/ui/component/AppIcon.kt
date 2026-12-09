package li.songe.gkd.ui.component

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import li.songe.gkd.util.appIconMapFlow
import li.songe.gkd.util.mapState

@Composable
private fun rememberDrawablePainter(drawable: Drawable) = remember(drawable) {
    BitmapPainter(drawable.toBitmap(128, 128).asImageBitmap())
}

@Composable
fun AppIcon(
    modifier: Modifier = Modifier,
    appId: String,
) {
    val scope = rememberCoroutineScope()
    val icon = remember(appId, scope) {
        appIconMapFlow.mapState(scope) { it[appId] }
    }.collectAsStateWithLifecycle().value
    val iconModifier = modifier.size(32.dp)
    if (icon != null) {
        Image(
            painter = rememberDrawablePainter(icon),
            contentDescription = null,
            modifier = iconModifier
        )
    } else {
        PerfIcon(
            imageVector = PerfIcon.Android,
            modifier = iconModifier
        )
    }
}
