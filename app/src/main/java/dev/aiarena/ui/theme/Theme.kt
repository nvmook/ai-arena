package dev.aiarena.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val ArenaDark = darkColorScheme(
    primary = Color(0xFFB8C4FF), secondary = Color(0xFFBBC7E8), tertiary = Color(0xFFE0B9F5),
    background = Color(0xFF10131A), surface = Color(0xFF10131A)
)
private val ArenaLight = lightColorScheme(
    primary = Color(0xFF4355A9), secondary = Color(0xFF565F78), tertiary = Color(0xFF76518B)
)

@Composable
fun AIArenaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> ArenaDark
        else -> ArenaLight
    }
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}
