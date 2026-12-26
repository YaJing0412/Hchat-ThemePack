package com.yutheme.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log

/** 九宫格气泡图片（源图像素四边不拉伸区）。 */
class BubblePatch(val bitmap: Bitmap, val left: Int, val top: Int, val right: Int, val bottom: Int)

/** 底栏 Tab 图标（Bitmaps 已解码；tint=true 时按选中/未选中用主题色着色）。 */
class TabIcon(val normal: Bitmap, val selected: Bitmap?, val tint: Boolean)

/**
 * 一次主题加载的运行时快照：主题参数 + 解码后的壁纸/气泡/图标 Bitmap。
 * 所有像素值在这里一次算好，绘制/布局阶段不再解析 JSON。
 */
class ThemeSession(
    val theme: Theme,
    val background: Bitmap?,
    val density: Float,
    val version: Int
) {
    val themeId: String get() = theme.id
    val styleKey: String = "v$version:${theme.id}"

    private fun dp(token: String, default: Float): Float = theme.dp(token, default) * density

    private fun dpAny(primary: String, fallback: String, default: Float): Float = when {
        theme.has(primary) -> theme.dp(primary, default) * density
        theme.has(fallback) -> theme.dp(fallback, default) * density
        else -> default * density
    }

    val cardColor: Int = theme.color("backdropCard", ThemeDefaults.BACKDROP_CARD)
    val barColor: Int = theme.color("backdropBar", ThemeDefaults.BACKDROP_BAR)
    val scrimColor: Int = theme.color("backdropScrim", ThemeDefaults.BACKDROP_SCRIM)
    val bottomColor: Int = theme.color("backdropBottom", ThemeDefaults.BACKDROP_BOTTOM)
    val footerColor: Int = theme.color("backdropFooter", ThemeDefaults.BACKDROP_FOOTER)
    val fallbackColor: Int = theme.color("backdropFallback", ThemeDefaults.BACKDROP_FALLBACK)
    val rimColor: Int = theme.color("glassRim", 0xFFFFFFFF.toInt())
    val dividerColor: Int = theme.color("divider", ThemeDefaults.DIVIDER)
    val textPrimary: Int = theme.color("textPrimary", ThemeDefaults.TEXT_PRIMARY)
    val textSecondary: Int = theme.color("textSecondary", ThemeDefaults.TEXT_SECONDARY)
    val textTertiary: Int = theme.color("textTertiary", ThemeDefaults.TEXT_TERTIARY)
    val textOnDark: Int = theme.color("textOnDark", ThemeDefaults.TEXT_ON_DARK)
    /** 由主题包主文字亮度自动推断主题是浅底（暗字）还是深底（白字），用于状态栏图标与对比度统一。 */
    val isLightTheme: Boolean = run {
        val lum = (Color.red(textPrimary) * 299 + Color.green(textPrimary) * 587 + Color.blue(textPrimary) * 114) / 1000
        lum < 140
    }
    val accentColor: Int = theme.color("accent", ThemeDefaults.ACCENT)
    val bubbleIn: Int = theme.color("bubbleIn", ThemeDefaults.BUBBLE_IN)
    val bubbleOut: Int = theme.color("bubbleOut", ThemeDefaults.BUBBLE_OUT)
    val bubbleInText: Int = theme.color("bubbleInText", ThemeDefaults.BUBBLE_IN_TEXT)
    val bubbleOutText: Int = theme.color("bubbleOutText", ThemeDefaults.BUBBLE_OUT_TEXT)
    /** 可选气泡图片（assets.bubbles.in/out 九宫格）；为空时按 bubbleIn/bubbleOut 颜色 + radiusBubble 绘制。 */
    val bubbleInPatch: BubblePatch? = decodeBubblePatch(theme, out = false)
    val bubbleOutPatch: BubblePatch? = decodeBubblePatch(theme, out = true)
    /** 纯色气泡是否在靠头像一侧画小尾巴（图片气泡自带造型时不画）。 */
    val bubbleTail: Boolean = theme.flag("bubbleTail", true)
    val bubbleTailPx: Float = 6f * density
    /** 悬浮底栏 4 个 Tab 的可替换图标（顺序：首页/通讯录/发现/我），缺省项为 null 走原生镜像。 */
    val bottomBarIcons: List<TabIcon?> = decodeTabIcons(theme)
    /** 底栏切换 Tab 时的液滴飞行动效（主题可用 tabSwitchEffect=false 关闭）。 */
    val tabSwitchEffect: Boolean = theme.flag("tabSwitchEffect", true)
    /** 聊天「+」加号面板：底色 / 磁贴底色 / 圆角 / 图标尺寸，全部可由主题 token 驱动。 */
    val panelColor: Int = theme.color("panelColor", ThemeDefaults.PANEL)
    val panelItemColor: Int = theme.color("panelItemColor", ThemeDefaults.PANEL_ITEM)
    /** 面板线框颜色（缺省沿用 glassRim 66% 高光）；panelColor 全透明时由它框住面板区域。 */
    val panelBorderColor: Int = theme.color("panelBorderColor", withAlpha(rimColor, 0x66))
    val panelBorderWidthPx: Float = dp("panelBorderWidth", ThemeDefaults.PANEL_BORDER_WIDTH).coerceAtLeast(0f)
    val panelCornerPx: Float = dp("panelRadius", ThemeDefaults.PANEL_RADIUS)
    val panelItemCornerPx: Float = dp("panelItemRadius", ThemeDefaults.PANEL_ITEM_RADIUS)
    val panelIconSizePx: Float = dp("panelIconSize", ThemeDefaults.PANEL_ICON_SIZE)
    /** 加号面板可替换图标：规范 key → Bitmap（assets.appPanel.icons 或 assets/icons/panel_<key>.png 约定）。 */
    val appPanelIcons: Map<String, Bitmap> = decodeAppPanelIcons(theme)
    /** 首页右上角「+」菜单可替换图标：规范 key → Bitmap（assets.menu.icons 或 assets/icons/menu_<key>.png）。 */
    val menuIcons: Map<String, Bitmap> = decodeNamedIcons(theme, theme.pack?.menuIconSpecs, "menu")
    /** 通讯录/发现/我 页面列表可替换图标：规范 key → Bitmap（assets.pageIcons 或 assets/icons/page_<key>.png）。 */
    val pageIcons: Map<String, Bitmap> = decodeNamedIcons(theme, theme.pack?.pageIconSpecs, "page")

    val cornerCardPx: Float = dp("radiusCard", ThemeDefaults.RADIUS_CARD)
    /** 兼容 theme.json 里的 barRadius 与旧字段 radiusBar。 */
    val barCornerPx: Float = dpAny("barRadius", "radiusBar", ThemeDefaults.RADIUS_BAR)
    val inputRadiusPx: Float = dp("radiusInput", ThemeDefaults.RADIUS_INPUT)
    val inputOutlineColor: Int = theme.color("inputOutlineColor", ThemeDefaults.INPUT_OUTLINE_COLOR)
    val inputOutlineWidthPx: Float = dp("inputOutlineWidth", ThemeDefaults.INPUT_OUTLINE_WIDTH).coerceAtLeast(1f)
    val bubbleRadiusPx: Float = dp("radiusBubble", ThemeDefaults.RADIUS_BUBBLE)
    val cardInsetPx: Int = dp("cardInset", ThemeDefaults.CARD_INSET).toInt()
    val cardGapPx: Int = dp("cardGap", ThemeDefaults.CARD_GAP).toInt()
    val rowMinHeightPx: Int = dp("rowMinHeight", ThemeDefaults.ROW_MIN_HEIGHT).toInt()
    val rowMaxHeightPx: Int = dp("rowMaxHeight", ThemeDefaults.ROW_MAX_HEIGHT).toInt()
    val bubblePadHPx: Int = dp("bubblePaddingH", ThemeDefaults.BUBBLE_PAD_H).toInt()
    val bubblePadVPx: Int = dp("bubblePaddingV", ThemeDefaults.BUBBLE_PAD_V).toInt()
    val glassBlurPx: Float = dp("glassBlur", ThemeDefaults.GLASS_BLUR).coerceIn(0f, 80f * density)
    val wallpaperBlurPx: Float = dp("wallpaperBlur", ThemeDefaults.WALLPAPER_BLUR).coerceIn(0f, 40f * density)
    val rimWidthPx: Float = (density * 1.0f).coerceAtLeast(1f)

    companion object {
        private const val TAG = "YuTheme"

        fun decodeBackground(bytes: ByteArray?, density: Float): Bitmap? {
            if (bytes == null || bytes.isEmpty()) return null
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                // 壁纸本身是虚化图，半分辨率解码即可，省 3/4 内存
                var sample = 2
                while (bounds.outWidth / sample > 1080) sample *= 2
                BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "decode background failed: ${t.message}")
                null
            }
        }

        private fun decodeAssetBitmap(theme: Theme, rel: String?): Bitmap? {
            val bytes = theme.pack?.assetBytes(rel) ?: return null
            if (bytes.isEmpty()) return null
            return try {
                BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "decode asset $rel failed: ${t.message}")
                null
            }
        }

        private fun decodeAppPanelIcons(theme: Theme): Map<String, Bitmap> {
            val out = HashMap<String, Bitmap>()
            val pack = theme.pack ?: return out
            for ((k, rel) in pack.appPanelIconSpecs) {
                decodeAssetBitmap(theme, rel)?.let { out[k] = it }
            }
            // 约定兜底：assets/icons/panel_<key>.png 无需在 theme.json 声明也会被识别（方便热替换单张图）
            for (rel in pack.files.keys) {
                val name = rel.substringAfterLast('/')
                if (!name.startsWith("panel_") || !name.endsWith(".png", ignoreCase = true)) continue
                val stem = name.removePrefix("panel_").let { it.substring(0, it.length - 4) }
                val key = PanelKeys.normalize(stem)
                if (key.isEmpty() || out.containsKey(key)) continue
                decodeAssetBitmap(theme, rel)?.let { out[key] = it }
            }
            return out
        }

        private fun decodeNamedIcons(theme: Theme, specs: Map<String, String>?, prefix: String): Map<String, Bitmap> {
            val out = HashMap<String, Bitmap>()
            val pack = theme.pack ?: return out
            specs?.forEach { (k, rel) ->
                decodeAssetBitmap(theme, rel)?.let { out[IconKeys.canonical(k)] = it }
            }
            // 约定兜底：assets/icons/<prefix>_<key>.png 无需在 theme.json 声明
            for (rel in pack.files.keys) {
                val name = rel.substringAfterLast('/')
                if (!name.startsWith(prefix + "_") || !name.endsWith(".png", ignoreCase = true)) continue
                val stem = name.removePrefix(prefix + "_").let { it.substring(0, it.length - 4) }
                val key = IconKeys.canonical(stem)
                if (key.isEmpty() || out.containsKey(key)) continue
                decodeAssetBitmap(theme, rel)?.let { out[key] = it }
            }
            return out
        }

        private fun decodeBubblePatch(theme: Theme, out: Boolean): BubblePatch? {
            val spec = if (out) theme.pack?.bubbleOutSpec else theme.pack?.bubbleInSpec
            if (spec == null) return null
            val bmp = decodeAssetBitmap(theme, spec.path) ?: return null
            val w = bmp.width
            val h = bmp.height
            if (w < 4 || h < 4) return null
            val ins = spec.insets
            val l = (ins?.getOrNull(0) ?: (w / 4)).coerceIn(1, w / 2)
            val t = (ins?.getOrNull(1) ?: (h / 4)).coerceIn(1, h / 2)
            val r = (ins?.getOrNull(2) ?: (w / 4)).coerceIn(1, w / 2)
            val b = (ins?.getOrNull(3) ?: (h / 4)).coerceIn(1, h / 2)
            return BubblePatch(bmp, l, t, r, b)
        }

        private fun decodeTabIcons(theme: Theme): List<TabIcon?> {
            val specs = theme.pack?.tabIconSpecs ?: return emptyList()
            if (specs.isEmpty()) return emptyList()
            return List(4) { i ->
                val spec = specs.getOrNull(i) ?: return@List null
                val normal = decodeAssetBitmap(theme, spec.normal) ?: return@List null
                val selected = decodeAssetBitmap(theme, spec.selected)
                TabIcon(normal, selected, spec.tint)
            }
        }

        fun blend(color: Int, other: Int, ratio: Float): Int {
            val r = ratio.coerceIn(0f, 1f)
            fun ch(c: Int) = Color.red(c) + ((Color.red(other) - Color.red(c)) * r).toInt()
            fun cg(c: Int) = Color.green(c) + ((Color.green(other) - Color.green(c)) * r).toInt()
            fun cb(c: Int) = Color.blue(c) + ((Color.blue(other) - Color.blue(c)) * r).toInt()
            return Color.argb(
                Color.alpha(color),
                ch(color).coerceIn(0, 255),
                cg(color).coerceIn(0, 255),
                cb(color).coerceIn(0, 255)
            )
        }

        fun withAlpha(color: Int, alpha: Int): Int =
            Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
