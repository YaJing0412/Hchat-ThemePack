package com.yutheme.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import com.yutheme.theme.ThemeSession

/**
 * 页面背景层：插在 FrostedContentView / content 的第 0 层，铺主题壁纸。
 *
 * 页面内容全部透明后自然透出这一层，不再需要「全树扫白底 + 每帧 preDraw 补白」。
 * 壁纸层通过 RenderEffect 做一次 GPU 高斯模糊（API 31+），叠在内容下方。
 */
class ThemeBackgroundView(context: Context, session: ThemeSession) : View(context) {
    var session: ThemeSession = session
        private set

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        applyEffect()
    }

    fun updateSession(newSession: ThemeSession) {
        if (newSession.styleKey == session.styleKey) return
        session = newSession
        applyEffect()
        invalidate()
    }

    private fun applyEffect() {
        // 壁纸在打包时已经烘焙过高斯模糊（build_visionglass.py），这里不再套 RenderEffect：
        // 全屏 RenderEffect 会在每帧重绘时跑一遍 GPU 模糊，是滑动掉帧的主因之一。只有主题显式
        // 要求运行时模糊（wallpaperBlur > 1.0 才启用）时才用。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val r = session.wallpaperBlurPx
            setRenderEffect(
                if (r > 2.75f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP) else null
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        WallpaperPainter.drawForView(canvas, this, session)
    }
}
