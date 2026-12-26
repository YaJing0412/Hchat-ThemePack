package com.yutheme.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log

/**
 * 一次主题加载的运行时快照：主题参数 + 解码后的壁纸 Bitmap。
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

    val cardColor: Int = theme.color("backdropCard", ThemeDefaults.BACKDROP_CARD)
    val barColor: Int = theme.color("backdropBar", ThemeDefaults.BACKDROP_BAR)
    val fallbackColor: Int = theme.color("backdropFallback", ThemeDefaults.BACKDROP_FALLBACK)
    val rimColor: Int = theme.color("glassRim", 0xFFFFFFFF.toInt())
    val dividerColor: Int = theme.color("divider", ThemeDefaults.DIVIDER)
    val textPrimary: Int = theme.color("textPrimary", ThemeDefaults.TEXT_PRIMARY)
    val textSecondary: Int = theme.color("textSecondary", ThemeDefaults.TEXT_SECONDARY)
    val accentColor: Int = theme.color("accent", ThemeDefaults.ACCENT)
    val bubbleIn: Int = theme.color("bubbleIn", ThemeDefaults.BUBBLE_IN)
    val bubbleOut: Int = theme.color("bubbleOut", ThemeDefaults.BUBBLE_OUT)
    val bubbleInText: Int = theme.color("bubbleInText", ThemeDefaults.BUBBLE_IN_TEXT)
    val bubbleOutText: Int = theme.color("bubbleOutText", ThemeDefaults.BUBBLE_OUT_TEXT)

    val cornerCardPx: Float = dp("radiusCard", ThemeDefaults.RADIUS_CARD)
    val barCornerPx: Float = dp("radiusBar", ThemeDefaults.RADIUS_BAR)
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
