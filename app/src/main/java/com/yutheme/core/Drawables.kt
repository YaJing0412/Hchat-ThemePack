package com.yutheme.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import com.yutheme.theme.BubblePatch
import com.yutheme.theme.ThemeSession

/**
 * 哨兵透明/纯色 Drawable（参考 DXWeChat TransparentSentinelDrawable）：
 * 1. 锁定颜色与 alpha，防止微信内部 mutate 后改回浅灰/纯黑。
 * 2. 提供 O(1) 类型标识，PreDraw 守护只需检查 `bg !is TransparentSentinelDrawable` 即可瞬间识别回弹。
 */
class TransparentSentinelDrawable(
    val lockedColor: Int = Color.TRANSPARENT
) : ColorDrawable(lockedColor) {
    override fun setColor(color: Int) {
        super.setColor(lockedColor)
    }

    override fun setAlpha(alpha: Int) {
        super.setAlpha(Color.alpha(lockedColor))
    }

    override fun mutate(): Drawable = this
}

/**
 * 锁定透明画笔（参考 DXWeChat LockedTransparentPaint）：
 * 替换微信自定义容器（ConversationListView / EdgeToEdgeWrapperLayout 等）在 onDraw 中
 * 直接绘制纯色/渐变遮罩的 Paint 字段，防止微信不走 background 而是直接往 Canvas 上刷黑/白底。
 */
class LockedTransparentPaint : Paint() {
    init {
        super.setColor(Color.TRANSPARENT)
        super.setAlpha(0)
        super.setShader(null)
    }

    override fun setColor(color: Int) {
        super.setColor(Color.TRANSPARENT)
    }

    override fun setAlpha(a: Int) {
        super.setAlpha(0)
    }

    override fun setARGB(a: Int, r: Int, g: Int, b: Int) {
        super.setARGB(0, 0, 0, 0)
    }

    override fun setShader(shader: Shader?): Shader? = super.setShader(null)
}

/**
 * 把主题壁纸 + 可读性底衬按「屏幕铺满 center-crop」画到任意 View 的 canvas 上。
 * 统一以窗口根视图屏幕坐标对齐，保证底层壁纸、顶栏切片与悬浮底栏胶囊无缝衔接。
 */
object WallpaperPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val viewLoc = IntArray(2)
    private val rootLoc = IntArray(2)
    private val drawRect = RectF()
    private val fillRect = RectF()

    fun drawForView(canvas: Canvas, view: View, session: ThemeSession) {
        val root = view.rootView
        val w = root.width.takeIf { it > 0 } ?: view.width
        val h = root.height.takeIf { it > 0 } ?: view.height
        if (w <= 0 || h <= 0) return
        fillRect.set(0f, 0f, view.width.toFloat().coerceAtLeast(w.toFloat()), view.height.toFloat().coerceAtLeast(h.toFloat()))
        drawInRect(canvas, view, session, fillRect, w, h)
    }

    /**
     * 供独立子窗口（PopupWindow，如首页右上角 + 号菜单）使用：
     * 以宿主 Activity 整屏坐标为基准切壁纸，确保弹出毛玻璃与底层首页壁纸严丝合缝对齐。
     */
    fun drawForPopupView(
        canvas: Canvas,
        view: View,
        session: ThemeSession,
        hostDecor: View?,
        rect: RectF
    ) {
        val dm = view.resources.displayMetrics
        val w = hostDecor?.width?.takeIf { it > 0 } ?: dm.widthPixels
        val h = hostDecor?.height?.takeIf { it > 0 } ?: dm.heightPixels
        if (w <= 0 || h <= 0) return
        val bitmap = session.background
        if (bitmap == null || bitmap.isRecycled) {
            canvas.drawColor(session.fallbackColor)
        } else {
            view.getLocationOnScreen(viewLoc)
            if (hostDecor != null && hostDecor.isAttachedToWindow) {
                hostDecor.getLocationOnScreen(rootLoc)
            } else {
                rootLoc[0] = 0
                rootLoc[1] = 0
            }
            val originX = viewLoc[0] - rootLoc[0]
            val originY = viewLoc[1] - rootLoc[1]
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            val scale = maxOf(w / bw, h / bh)
            val dw = bw * scale
            val dh = bh * scale
            val left = (w - dw) / 2f - originX
            val top = (h - dh) / 2f - originY
            drawRect.set(left, top, left + dw, top + dh)
            canvas.drawBitmap(bitmap, null, drawRect, paint)
        }
        scrimPaint.color = session.scrimColor
        canvas.drawRect(rect, scrimPaint)
    }

    /** 供 Window / decor child0 背景使用：bounds 即整个窗口区域。 */
    fun drawWindow(canvas: Canvas, bounds: Rect, session: ThemeSession) {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return
        val bitmap = session.background
        if (bitmap == null || bitmap.isRecycled) {
            canvas.drawColor(session.fallbackColor)
        } else {
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            val scale = maxOf(w / bw, h / bh)
            val dw = bw * scale
            val dh = bh * scale
            val left = bounds.left + (w - dw) / 2f
            val top = bounds.top + (h - dh) / 2f
            drawRect.set(left, top, left + dw, top + dh)
            canvas.drawBitmap(bitmap, null, drawRect, paint)
        }
        scrimPaint.color = session.scrimColor
        canvas.drawRect(bounds, scrimPaint)
    }

    private fun drawInRect(canvas: Canvas, view: View, session: ThemeSession, rect: RectF, w: Int, h: Int) {
        val bitmap = session.background
        if (bitmap == null || bitmap.isRecycled) {
            canvas.drawColor(session.fallbackColor)
        } else {
            view.getLocationOnScreen(viewLoc)
            view.rootView.getLocationOnScreen(rootLoc)
            val originX = viewLoc[0] - rootLoc[0]
            val originY = viewLoc[1] - rootLoc[1]
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            val scale = maxOf(w / bw, h / bh)
            val dw = bw * scale
            val dh = bh * scale
            val left = (w - dw) / 2f - originX
            val top = (h - dh) / 2f - originY
            drawRect.set(left, top, left + dw, top + dh)
            canvas.drawBitmap(bitmap, null, drawRect, paint)
        }
        scrimPaint.color = session.scrimColor
        canvas.drawRect(rect, scrimPaint)
    }
}

/** 窗口与根容器背景：整窗壁纸 + 可读性底衬。 */
class WallpaperDrawable(private var session: ThemeSession) : Drawable() {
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
        WallpaperPainter.drawWindow(canvas, bounds, session)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** 顶栏背景：与页面壁纸按屏幕坐标对齐的壁纸切片 + 极淡底部分割线。 */
class TopBarWallpaperDrawable(private var session: ThemeSession) : Drawable() {
    var styleKey: String = session.styleKey + ":topBar"
        private set

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val nextKey = newSession.styleKey + ":topBar"
        if (nextKey == styleKey) return false
        session = newSession
        styleKey = nextKey
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        dividerPaint.color = ThemeSession.withAlpha(session.dividerColor, 0x18)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val view = callback as? View
        if (view != null) WallpaperPainter.drawForView(canvas, view, session)
        else canvas.drawColor(session.fallbackColor)
        canvas.drawRect(
            b.left.toFloat(),
            b.bottom - session.rimWidthPx,
            b.right.toFloat(),
            b.bottom.toFloat(),
            dividerPaint
        )
    }

    override fun setAlpha(alpha: Int) {
        dividerPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        dividerPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 独立悬浮底栏胶囊背景：圆角裁剪壁纸切片 + 磨砂半透白层 + 高光细边。
 * 由 FloatingBottomBarModule 直接挂在独立悬浮胶囊容器上，不侵入微信原底栏。
 */
class FloatingCapsuleDrawable(private var session: ThemeSession) : Drawable() {
    var styleKey: String = session.styleKey + ":capsule"
        private set

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val clipPath = Path()

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val nextKey = newSession.styleKey + ":capsule"
        if (nextKey == styleKey) return false
        session = newSession
        styleKey = nextKey
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        fillPaint.color = session.bottomColor
        rimPaint.color = ThemeSession.withAlpha(session.rimColor, 0x66)
        rimPaint.strokeWidth = session.rimWidthPx
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val half = rimPaint.strokeWidth / 2f
        rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val radius = (rect.height() / 2f).coerceAtMost(session.barCornerPx)
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)

        val view = callback as? View
        canvas.save()
        canvas.clipPath(clipPath)
        if (view != null) WallpaperPainter.drawForView(canvas, view, session)
        else canvas.drawColor(session.fallbackColor)
        canvas.drawRect(rect, fillPaint)
        canvas.restore()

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
 * 聊天输入框描边：全透明背景 + 主题 token 驱动的细圆角描边，不建多余渐变。
 */
class InputOutlineDrawable(private var session: ThemeSession) : Drawable() {
    var styleKey: String = session.styleKey + ":inputOutline"
        private set

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val nextKey = newSession.styleKey + ":inputOutline"
        if (nextKey == styleKey) return false
        session = newSession
        styleKey = nextKey
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        strokePaint.color = session.inputOutlineColor
        strokePaint.strokeWidth = session.inputOutlineWidthPx
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val half = strokePaint.strokeWidth / 2f
        rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
        if (rect.width() <= 4f || rect.height() <= 4f) return
        val radius = session.inputRadiusPx.coerceAtMost(rect.height() / 2f)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 悬浮毛玻璃弹出菜单背景（与底栏 FloatingCapsuleDrawable 统一视觉体系）：
 * 圆角裁剪（按宿主全屏坐标对齐的壁纸切片）+ 同款磨砂半透白层 + 高光细边。
 */
class FloatingGlassPopupDrawable(
    private var session: ThemeSession,
    hostDecor: View?
) : Drawable() {
    var styleKey: String = session.styleKey + ":glassPopup"
        private set

    private val hostRef = java.lang.ref.WeakReference(hostDecor)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val clipPath = Path()

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val nextKey = newSession.styleKey + ":glassPopup"
        if (nextKey == styleKey) return false
        session = newSession
        styleKey = nextKey
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        fillPaint.color = session.bottomColor
        rimPaint.color = ThemeSession.withAlpha(session.rimColor, 0x66)
        rimPaint.strokeWidth = session.rimWidthPx
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val half = rimPaint.strokeWidth / 2f
        rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val radius = (16f * session.density).coerceAtMost(minOf(rect.width(), rect.height()) / 2f)
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)

        val view = callback as? View
        canvas.save()
        canvas.clipPath(clipPath)
        if (view != null) {
            WallpaperPainter.drawForPopupView(canvas, view, session, hostRef.get(), rect)
        } else {
            canvas.drawColor(session.fallbackColor)
        }
        canvas.drawRect(rect, fillPaint)
        canvas.restore()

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
 * 聊天气泡 Drawable（替换微信原生 BubbleDrawable）：
 *  - 主题包提供 assets.bubbles.in / out 图片时：按四边 insets 做九宫格拉伸（角保持原尺寸，边与中心拉伸）；
 *  - 未提供图片时：用 bubbleIn / bubbleOut 颜色 + radiusBubble 画圆角气泡，并在靠头像一侧画小尾巴。
 * 颜色 / 图片 / 圆角全部来自 [ThemeSession]，热加载换主题时 updateSession 立即生效。
 */
class BubbleDrawable(
    private var session: ThemeSession,
    val outgoing: Boolean
) : Drawable() {
    var styleKey: String = session.styleKey + (if (outgoing) ":bubbleOut" else ":bubbleIn")
        private set

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val body = RectF()
    private val src = Rect()
    private val dst = Rect()

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val next = newSession.styleKey + (if (outgoing) ":bubbleOut" else ":bubbleIn")
        if (next == styleKey) return false
        session = newSession
        styleKey = next
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        fillPaint.color = if (outgoing) session.bubbleOut else session.bubbleIn
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val patch = if (outgoing) session.bubbleOutPatch else session.bubbleInPatch
        if (patch != null) {
            drawNinePatch(canvas, b, patch)
            return
        }
        val radius = session.bubbleRadiusPx.coerceAtMost(b.height() / 2f).coerceAtLeast(0f)
        val tailW = if (session.bubbleTail) session.bubbleTailPx.coerceAtMost(b.width() * 0.25f) else 0f
        val left = b.left + if (!outgoing) tailW else 0f
        val right = b.right - if (outgoing) tailW else 0f
        body.set(left, b.top.toFloat(), right, b.bottom.toFloat())
        path.reset()
        path.addRoundRect(body, radius, radius, Path.Direction.CW)
        if (tailW > 0f) {
            val tailH = (tailW * 1.7f).coerceAtMost(body.height() * 0.5f)
            if (!outgoing) {
                // 接收气泡：尾巴在左上角指向左侧头像
                path.moveTo(body.left + 0.5f, body.top + tailH * 0.25f)
                path.lineTo(b.left.toFloat(), body.top + tailH * 0.05f)
                path.lineTo(body.left + 0.5f, body.top + tailH)
                path.close()
            } else {
                // 发出气泡：尾巴在右上角指向右侧头像
                path.moveTo(body.right - 0.5f, body.top + tailH * 0.25f)
                path.lineTo(b.right.toFloat(), body.top + tailH * 0.05f)
                path.lineTo(body.right - 0.5f, body.top + tailH)
                path.close()
            }
        }
        canvas.drawPath(path, fillPaint)
    }

    private fun drawNinePatch(canvas: Canvas, b: Rect, p: BubblePatch) {
        val bmp = p.bitmap
        if (bmp.isRecycled) return
        val bw = bmp.width
        val bh = bmp.height
        val l = p.left.coerceIn(0, bw / 2)
        val r = p.right.coerceIn(0, bw / 2)
        val t = p.top.coerceIn(0, bh / 2)
        val bo = p.bottom.coerceIn(0, bh / 2)
        val dw = b.width()
        val dh = b.height()
        // 目标尺寸小于四角之和时按比例压缩角区，避免中间区为负宽
        val dl: Int
        val dr: Int
        if (l + r > dw) {
            dl = (dw.toLong() * l / (l + r).coerceAtLeast(1)).toInt()
            dr = dw - dl
        } else {
            dl = l; dr = r
        }
        val dt: Int
        val db: Int
        if (t + bo > dh) {
            dt = (dh.toLong() * t / (t + bo).coerceAtLeast(1)).toInt()
            db = dh - dt
        } else {
            dt = t; db = bo
        }
        val sx = intArrayOf(0, l, bw - r, bw)
        val sy = intArrayOf(0, t, bh - bo, bh)
        val dx = intArrayOf(b.left, b.left + dl, b.right - dr, b.right)
        val dy = intArrayOf(b.top, b.top + dt, b.bottom - db, b.bottom)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                val sl = sx[col]
                val sr = sx[col + 1]
                val st = sy[row]
                val sb = sy[row + 1]
                if (sr <= sl || sb <= st) continue
                val x0 = dx[col]
                val x1 = dx[col + 1]
                val y0 = dy[row]
                val y1 = dy[row + 1]
                if (x1 <= x0 || y1 <= y0) continue
                src.set(sl, st, sr, sb)
                dst.set(x0, y0, x1, y1)
                canvas.drawBitmap(bmp, src, dst, bitmapPaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        bitmapPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        bitmapPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 聊天「+」加号面板（AppPanel）背景：顶部两角圆角的主题玻璃面板。
 *  - 先按屏幕坐标对齐画一层壁纸切片（与聊天背景连续、透出主题色调）；
 *  - 再叠 token `panelColor` 半透主题色层与细高光描边；
 *  - 底部与屏幕底边平齐不圆角（radii 仅前两组非 0）。
 * 颜色 / 圆角全部来自 [ThemeSession]，热加载换主题时 updateSession 立即生效。
 */
class AppPanelSurfaceDrawable(private var session: ThemeSession) : Drawable() {
    var styleKey: String = session.styleKey + ":appPanel"
        private set

    private var lastKickAt = 0L

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val borderRect = RectF()
    private val clipPath = Path()
    private val borderPath = Path()
    private val radii = FloatArray(8)

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val next = newSession.styleKey + ":appPanel"
        if (next == styleKey) return false
        session = newSession
        styleKey = next
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        fillPaint.color = session.panelColor
        rimPaint.color = session.panelBorderColor
        rimPaint.strokeWidth = session.panelBorderWidthPx
    }

    /**
     * 面板展开/收起是平移（translation）动画，不触发重绘：首次 draw 可能发生在 view 还在屏幕底外的起点
     * （实测 loc=0,2352），壁纸切片按那时的屏幕坐标取图，位图被动画整体搬进屏幕后，顶部露出的那截切片
     * 就是错位的（屏底壁纸色），直到下一次 invalidate 才消失（翻页/滚动会触发，所以"滑一下就好了"）。
     * 每次新一轮展开的首帧后，在动画时段内补几帧 invalidate，动画结束后以最终位置重绘切片。
     */
    private fun ensureSettledRedraw(view: View) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastKickAt < 600L) return
        lastKickAt = now
        for (delay in longArrayOf(90L, 200L, 340L, 500L)) {
            view.postDelayed({ view.invalidate() }, delay)
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val hostView = callback as? View
        if (hostView != null) ensureSettledRedraw(hostView)
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        val r = session.panelCornerPx.coerceAtMost(minOf(rect.width(), rect.height()) / 2f)
        radii[0] = r; radii[1] = r; radii[2] = r; radii[3] = r
        radii[4] = 0f; radii[5] = 0f; radii[6] = 0f; radii[7] = 0f
        clipPath.reset()
        clipPath.addRoundRect(rect, radii, Path.Direction.CW)

        val view = callback as? View
        canvas.save()
        canvas.clipPath(clipPath)
        if (view != null) WallpaperPainter.drawForView(canvas, view, session)
        else canvas.drawColor(session.fallbackColor)
        // panelColor 全透明（0x00000000）时不叠色，面板区域就是背景壁纸本身
        if (Color.alpha(session.panelColor) > 0) canvas.drawRect(rect, fillPaint)
        canvas.restore()

        // 线框：内缩半个线宽，保证整条线完整落在面板边界内
        val sw = session.panelBorderWidthPx
        if (Color.alpha(session.panelBorderColor) > 0 && sw > 0f) {
            val half = sw / 2f
            borderRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
            if (borderRect.width() > 0f && borderRect.height() > 0f) {
                val br = (r - half).coerceAtLeast(0f)
                radii[0] = br; radii[1] = br; radii[2] = br; radii[3] = br
                borderPath.reset()
                borderPath.addRoundRect(borderRect, radii, Path.Direction.CW)
                canvas.drawPath(borderPath, rimPaint)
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

/**
 * 加号面板单个图标磁贴：主题圆角玻璃底 + 可选主题资产图标（居中绘制）。
 * icon 为 null 时只画玻璃底，由 AppPanelModule 把原生 glyph 染成主题文字色。
 */
class AppPanelTileDrawable(
    private var session: ThemeSession,
    val key: String,
    val icon: Bitmap?
) : Drawable() {
    var styleKey: String = styleKeyOf(session, key, icon)
        private set

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val dst = Rect()

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val next = styleKeyOf(newSession, key, icon)
        if (next == styleKey) return false
        session = newSession
        styleKey = next
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        fillPaint.color = session.panelItemColor
        rimPaint.color = ThemeSession.withAlpha(session.rimColor, 0x55)
        rimPaint.strokeWidth = session.rimWidthPx
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val half = rimPaint.strokeWidth / 2f
        rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val radius = session.panelItemCornerPx.coerceAtMost(minOf(rect.width(), rect.height()) / 2f)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
        val bmp = icon
        if (bmp != null && !bmp.isRecycled) {
            val size = session.panelIconSizePx.coerceAtMost(minOf(b.width(), b.height()) * 0.86f)
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val halfSize = size / 2f
            dst.set(
                (cx - halfSize).toInt(), (cy - halfSize).toInt(),
                (cx + halfSize).toInt(), (cy + halfSize).toInt()
            )
            if (dst.width() > 0 && dst.height() > 0) canvas.drawBitmap(bmp, null, dst, iconPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        rimPaint.alpha = alpha
        iconPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        iconPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun styleKeyOf(session: ThemeSession, key: String, icon: Bitmap?): String =
            session.styleKey + ":panelTile:" + key + ":" + (if (icon != null) System.identityHashCode(icon) else 0)
    }
}

/**
 * 主题包位图图标 Drawable（通讯录/发现/我 页面图标、首页「+」菜单图标等通用）：
 * 按比例居中绘制整张资产图（PNG 自带圆角/透明底），并携带 key + styleKey 供哨兵/热更新识别。
 */
class AssetIconDrawable(
    val bitmap: Bitmap,
    val key: String,
    val styleKey: String
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = minOf(b.width() / bw, b.height() / bh)
        val w = bw * scale
        val h = bh * scale
        val l = b.left + (b.width() - w) / 2f
        val t = b.top + (b.height() - h) / 2f
        dst.set(l, t, l + w, t + h)
        canvas.drawBitmap(bitmap, null, dst, paint)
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
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = bitmap.width
    override fun getIntrinsicHeight(): Int = bitmap.height
}

/**
 * 表情面板列表顶部细分隔线（替代 NestedBounceView 原生黑色渐变阴影 foreground）：
 * 仅画顶部 `rimWidthPx` 高的一条 divider 色细线，跟随主题刷新。
 */
class PanelTopDividerDrawable(private var session: ThemeSession) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        sync()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        if (newSession.styleKey == session.styleKey) return false
        session = newSession
        sync()
        invalidateSelf()
        return true
    }

    private fun sync() {
        paint.color = session.dividerColor
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + session.rimWidthPx, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated by Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 表情面板右下角删除键底片：原生为白色圆角 shape（emoji_panel_delete_btn，8dp 圆角），
 * 换成主题圆角玻璃底（`panelItemColor` + `panelItemRadius` + `rimColor` 细描边）；
 * `panelItemColor` 全透明时退 `rimColor` 60% 白，保证深色/透明主题下仍有可点区域。
 * 按下态叠 `accent` 20%，跟随主题刷新（updateSession）。
 */
class EmojiDeleteBgDrawable(private var session: ThemeSession) : Drawable() {
    var styleKey: String = styleKeyOf(session)
        private set

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    init {
        syncPaints()
    }

    fun updateSession(newSession: ThemeSession): Boolean {
        val next = styleKeyOf(newSession)
        if (next == styleKey) return false
        session = newSession
        styleKey = next
        syncPaints()
        invalidateSelf()
        return true
    }

    private fun syncPaints() {
        rimPaint.color = ThemeSession.withAlpha(session.rimColor, 0x55)
        rimPaint.strokeWidth = session.rimWidthPx
    }

    private fun normalFill(): Int {
        val item = session.panelItemColor
        return if (Color.alpha(item) > 0) item else ThemeSession.withAlpha(session.rimColor, 0x99)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val pressed = (callback as? View)?.isPressed == true
        fillPaint.color = if (pressed) ThemeSession.withAlpha(session.accentColor, 0x33) else normalFill()
        val half = rimPaint.strokeWidth / 2f
        rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val r = session.panelItemCornerPx.coerceAtMost(minOf(rect.width(), rect.height()) / 2f)
        canvas.drawRoundRect(rect, r, r, fillPaint)
        if (rimPaint.strokeWidth > 0f && Color.alpha(rimPaint.color) > 0) {
            canvas.drawRoundRect(rect, r, r, rimPaint)
        }
    }

    override fun setState(stateSet: IntArray): Boolean {
        invalidateSelf()
        return super.setState(stateSet)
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

    @Deprecated("Deprecated by Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun styleKeyOf(session: ThemeSession): String = session.styleKey + ":emojiDelBg"
    }
}
