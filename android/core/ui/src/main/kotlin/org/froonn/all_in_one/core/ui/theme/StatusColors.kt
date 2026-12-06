package org.froonn.all_in_one.core.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import org.froonn.all_in_one.core.model.StatusTone

@Immutable
data class StatusColorPair(
    val content: Color,
    val container: Color,
)

@Immutable
data class StatusColors(
    val active: StatusColorPair,
    val warning: StatusColorPair,
    val error: StatusColorPair,
    val info: StatusColorPair,
    val neutral: StatusColorPair,
) {
    fun forTone(tone: StatusTone): StatusColorPair = when (tone) {
        StatusTone.ACTIVE -> active
        StatusTone.WARNING -> warning
        StatusTone.ERROR -> error
        StatusTone.INFO -> info
        StatusTone.NEUTRAL -> neutral
    }
}

val LightStatusColors = StatusColors(
    active = StatusColorPair(content = Color(0xFF137333), container = Color(0xFFDDF4E4)),
    warning = StatusColorPair(content = Color(0xFFB06000), container = Color(0xFFFEF0D7)),
    error = StatusColorPair(content = Color(0xFFC5221F), container = Color(0xFFFDE2E1)),
    info = StatusColorPair(content = Color(0xFF1967D2), container = Color(0xFFDCEBFF)),
    neutral = StatusColorPair(content = Color(0xFF4B5563), container = Color(0xFFE9EDF2)),
)

val DarkStatusColors = StatusColors(
    active = StatusColorPair(content = Color(0xFF6DD58C), container = Color(0xFF133320)),
    warning = StatusColorPair(content = Color(0xFFFFB74D), container = Color(0xFF3B280D)),
    error = StatusColorPair(content = Color(0xFFF28B82), container = Color(0xFF3F1717)),
    info = StatusColorPair(content = Color(0xFF7CACF8), container = Color(0xFF162A4A)),
    neutral = StatusColorPair(content = Color(0xFFA0AABB), container = Color(0xFF232833)),
)

val LocalStatusColors = staticCompositionLocalOf { LightStatusColors }
