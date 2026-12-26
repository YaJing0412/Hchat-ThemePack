package com.yutheme.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import com.yutheme.theme.ThemeSession

/** 把主题壁纸按「屏幕铺满 center-crop」画到任意 View 的 canvas 上（按屏幕坐标对齐，多个层拼起来无缝）。 */
object WallpaperPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun drawForView(canvas: Canvas, view: View, session: ThemeSession) {
        val root = view.rootView
        val w = root.width.takeIf { it > 0 } ?: view.width
        val h = root.height.takeIf { it > 0 } ?: view.height
        if (w <= 0 || h <= 0) return
        val bitmap = session.background
        if (bitmap == null || bitmap.isRecycled) {
            canvas.drawColor(session.fallbackColor)
            return
        }
        val vLoc = IntArray(2)
        val rLoc = IntArray(2)
        view.getLocationOnScreen(vLoc)
        root.getLocationOnScreen(rLoc)
        val originX = vLoc[0] - rLoc[0]
        val originY = vLoc[1] - rLoc[1]
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val scale = maxOf(w / bw, h / bh)
        val dw = bw * scale
        val dh = bh * scale
        val left = (w - dw) / 2f - originX
        val top = (h - dh) / 2f - originY
        val dst = RectF(left, top, left + dw, top + dh)
        canvas.drawBitmap(bitmap, null, dst, paint)
    }
}

/** 窗口背景：整窗壁纸（与页面内背景层同一套屏幕坐标，无缝）。 */
class WallpaperDrawable(private var session: ThemeSession) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var styleKey: String = session.styleKey
        private set

    fun updateSession(newSession: ThemeSession): Boolean {
        if (newSession.styleKey == styleKey) return false
        session = newSession
        styleKey = newSession.styleKey
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val bitmap = session.background
        if (bitmap == null || bitmap.isRecycled) {
            canvas.drawColor(session.fallbackColor)
            return
        }
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val scale = maxOf(b.width() / bw, b.height() / bh)
        val dw = bw * scale
        val dh = bh * scale
        val left = b.left + (b.width() - dw) / 2f
        val top = b.top + (b.height() - dh) / 2f
        canvas.drawBitmap(bitmap, null, RectF(left, top, left + dw, top + dh), paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** 列表行玻璃卡片：半透明暖白渐变 + 高光描边。 */
class GlassCardDrawable(private val session: ThemeSession) : Drawable() {
    val styleKey: String = session.styleKey + ":card"
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val radius = session.cornerCardPx
    private var shaderHeight = -1

    init {
        val card = session.cardColor
        val top = ThemeSession.withAlpha(
            ThemeSession.blend(card, Color.WHITE, 0.35f),
            (Color.alpha(card) + 14).coerceAtMost(255)
        )
        rimPaint.color = ThemeSession.withAlpha(session.rimColor, 0x66)
        rimPaint.strokeWidth = session.rimWidthPx
        fillPaint.shader = LinearGradient(0f, 0f, 0f, 1f, top, card, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        // 左右 cardInset、上下 cardGap/2：统一由 drawable 画留白（ListView 行拿不到 MarginLayoutParams，
        // 以前只改 margin 导致我页/发现页卡片贴边、上下粘连）
        val inX = session.cardInsetPx.toFloat()
        val inY = session.cardGapPx / 2f
        if (b.width() - inX * 2 < 8f || b.height() - inY * 2 < 8f) return
        if (shaderHeight != b.height()) {
            shaderHeight = b.height()
            val card = session.cardColor
            val top = ThemeSession.withAlpha(
                ThemeSession.blend(card, Color.WHITE, 0.35f),
                (Color.alpha(card) + 14).coerceAtMost(255)
            )
            fillPaint.shader = LinearGradient(
                0f, b.top.toFloat(), 0f, b.bottom.toFloat(), top, card, Shader.TileMode.CLAMP
            )
        }
        val half = session.rimWidthPx / 2f
        rect.set(b.left + inX + half, b.top + inY + half, b.right - inX - half, b.bottom - inY - half)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        rimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** 消息气泡：圆角 + 竖向渐变 + 细描边；自带 padding（TextView 设为 background 时自动应用）。 */
class BubbleDrawable(
    private val session: ThemeSession,
    val outgoing: Boolean
) : Drawable() {
    val styleKey: String = session.styleKey + if (outgoing) ":bubbleOut" else ":bubbleIn"
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val radius = session.bubbleRadiusPx
    private var shaderHeight = -1

    init {
        rimPaint.color = if (outgoing) {
            ThemeSession.withAlpha(session.rimColor, 0x30)
        } else {
            ThemeSession.withAlpha(Color.WHITE, 0xCC)
        }
        rimPaint.strokeWidth = session.rimWidthPx
    }

    override fun getPadding(padding: Rect): Boolean {
        padding.set(session.bubblePadHPx, session.bubblePadVPx, session.bubblePadHPx, session.bubblePadVPx)
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        if (shaderHeight != b.height()) {
            shaderHeight = b.height()
            val base = if (outgoing) session.bubbleOut else session.bubbleIn
            val topColor = ThemeSession.withAlpha(
                ThemeSession.blend(base, Color.WHITE, if (outgoing) 0.14f else 0.25f),
                Color.alpha(base)
            )
            val bottomColor = ThemeSession.withAlpha(
                ThemeSession.blend(base, Color.BLACK, if (outgoing) 0.08f else 0.04f),
                Color.alpha(base)
            )
            fillPaint.shader = LinearGradient(
                0f, b.top.toFloat(), 0f, b.bottom.toFloat(), topColor, bottomColor, Shader.TileMode.CLAMP
            )
        }
        val half = session.rimWidthPx / 2f
        rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        rimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 透明玻璃条（顶栏 / 悬浮底栏 / 聊天输入栏）：直接替换微信 View 的 background（Weave 同款做法）。
 * 参考图是 visionOS「全透明」：底色只有 6~10% 白，壁纸直接透出来，只留一圈白描边 + 一条分隔线。
 */
class GlassBarDrawable(
    private val session: ThemeSession,
    val barStyle: Int
) : Drawable() {
    companion object {
        const val STYLE_TOP = 0
        /** 悬浮底栏：四周留边的胶囊。 */
        const val STYLE_BOTTOM = 1
        /** 聊天输入栏：整条淡玻璃。 */
        const val STYLE_FOOTER = 2
    }

    val styleKey: String = session.styleKey + ":bar" + barStyle
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val density = session.density

    init {
        rimPaint.color = ThemeSession.withAlpha(session.rimColor, 0x40)
        rimPaint.strokeWidth = session.rimWidthPx
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width()
        val h = b.height()
        if (w <= 0 || h <= 0) return
        val left = b.left.toFloat()
        val top = b.top.toFloat()
        val right = left + w
        val bottom = top + h
        // 下拉小程序面板展开时，顶栏随手上浮在深色面板上；这时改画暗玻璃，避免发亮一闪
        if (barStyle == STYLE_TOP && PageDecorator.isTaskPanelShowing()) {
            fillPaint.shader = null
            fillPaint.color = 0x8C000000.toInt()
            canvas.drawRect(left, top, right, bottom, fillPaint)
            return
        }
        val view = callback as? View
        fillPaint.shader = null
        fillPaint.color = session.barColor
        when (barStyle) {
            STYLE_TOP, STYLE_FOOTER -> {
                // 画同位置壁纸切片 + 10% 白：视觉上就是全透明（和壁纸严丝合缝），
                // 同时挡住滚动经过的内容，不会和标题/输入框叠字。
                if (view != null) WallpaperPainter.drawForView(canvas, view, session) else canvas.drawColor(session.fallbackColor)
                canvas.drawRect(left, top, right, bottom, fillPaint)
                fillPaint.color = ThemeSession.withAlpha(0xFFFFFFFF.toInt(), 0x10)
                canvas.drawRect(left, top, right, top + (1.5f * density).coerceAtMost(h.toFloat()), fillPaint)
                fillPaint.color = ThemeSession.withAlpha(session.dividerColor, 0x26)
                val lineY = if (barStyle == STYLE_TOP) bottom - session.rimWidthPx else top
                canvas.drawRect(left, lineY, right, lineY + session.rimWidthPx, fillPaint)
            }
            else -> {
                // 悬浮胶囊：左右 22dp、上 6dp、下 10dp 留边；圆角裁剪后画壁纸切片 + 30% 白 + 描边
                val insetX = 22f * density
                rect.set(left + insetX, top + 6f * density, right - insetX, bottom - 10f * density)
                if (rect.width() <= 0f || rect.height() <= 0f) return
                val r = (rect.height() / 2f).coerceAtMost(session.barCornerPx)
                val path = Path()
                path.addRoundRect(rect, r, r, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(path)
                if (view != null) WallpaperPainter.drawForView(canvas, view, session) else canvas.drawColor(session.fallbackColor)
                fillPaint.color = ThemeSession.withAlpha(0xFFFFFFFF.toInt(), 0x4D)
                canvas.drawRect(rect, fillPaint)
                canvas.restore()
                fillPaint.color = ThemeSession.withAlpha(0xFFFFFFFF.toInt(), 0x14)
                fillPaint.shader = null
                canvas.drawRoundRect(rect, r, r, fillPaint)
                canvas.drawRoundRect(rect, r, r, rimPaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        rimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
