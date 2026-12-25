package h.Hchat.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/** 主题的 Compose 注入点：设置页根部提供，未注入时回落到内置默认。 */
internal val LocalHchatTheme = compositionLocalOf<HchatTheme> {
    HchatThemeResolver.builtin(HchatThemeAppearance.LIGHT)
}

/** B 端 Compose 叠加层直接取与设置页一致的主题色板（悬浮底栏 / 顶栏 / 快捷工具栏等）。 */
@Composable
internal fun hchatMiuixColors(isDark: Boolean): Colors {
    val context = LocalContext.current
    return HchatThemeStore.current(context, isDark).toMiuixColors(isDark)
}

@Composable
internal fun HchatTheme.toMiuixColors(isDark: Boolean): Colors {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = Color(color("accent")),
        onPrimary = Color(color("onAccent")),
        background = Color(color("page")),
        onBackground = Color(color("textPrimary")),
        onBackgroundVariant = Color(color("textSecondary")),
        surface = Color(color("surface")),
        onSurface = Color(color("textPrimary")),
        surfaceVariant = Color(color("surfaceAlt")),
        onSurfaceSecondary = Color(color("textSecondary")),
        onSurfaceVariantSummary = Color(color("textSecondary")),
        onSurfaceVariantActions = Color(color("textSecondary")),
        secondaryVariant = Color(color("surfaceSunken")),
        onSecondaryVariant = Color(color("textSecondary")),
        dividerLine = Color(color("divider")),
        outline = Color(color("strokeColor")),
        surfaceContainer = Color(color("surface")),
        onSurfaceContainer = Color(color("textPrimary")),
        surfaceContainerHigh = Color(color("surfaceRaised")),
        onSurfaceContainerHigh = Color(color("textPrimary"))
    )
}