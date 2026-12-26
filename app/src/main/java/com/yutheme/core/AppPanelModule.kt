package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.yutheme.theme.PanelKeys
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * 聊天「+」加号面板（AppPanel）主题化模块：
 *  1. 面板底色：清掉外层 NinePatchDrawable，内层中性浅色容器改挂 [AppPanelSurfaceDrawable]
 *     （壁纸切片 + token `panelColor` 半透主题色 + 顶部圆角高光），不再是原生纯灰白 #F7F7F7；
 *  2. 图标磁贴：每项底部的 151×151 白色圆角方块改挂 [AppPanelTileDrawable]（token `panelItemColor` 玻璃底）；
 *  3. 图标替换：主题包 `assets.appPanel.icons`（或约定 `assets/icons/panel_<key>.png`）按标签语义
 *     （相册/拍摄/视频通话/位置/红包/礼物/转账/问小微/收藏…）匹配，命中则用主题资产绘制并隐藏原生 glyph；
 *     未命中则把原生 glyph 染成 `textPrimary` 主题色。
 *  4. 防回弹：面板表面与每个磁贴登记 GuardRegistry（KIND_APP_PANEL / KIND_APP_PANEL_ITEM）；
 *     关闭总开关时全部走 ViewStateBackup 还原（背景 / 可见性 / ColorFilter）。
 *
 * 微信 8.0.81 结构（真机实测）：
 *   AppPanel(LinearLayout)
 *     └ LinearLayout[ColorDrawable#fff7f7f7]  ← 主题面板表面
 *         ├ MMFlipper → AppGrid × N
 *         │   └ LinearLayout(单项) → FrameLayout → LinearLayout
 *         │        ├ RelativeLayout[151×151] → ImageView(白色圆角磁贴 StateListDrawable)
 *         │        │                         → WeImageView(原生 glyph 151×151)
 *         │        │                         → CdnImageView(隐藏)
 *         │        └ TextView(标签："相册"/"拍摄"...)
 *         └ MMDotView(分页点)
 */
object AppPanelModule {
    private const val TAG = "YuTheme"

    /** 防递归：onLayout Hook 内直接改背景会触发 requestLayout，用标记避免重入。 */
    private var styling = false

    fun install(classLoader: ClassLoader) {
        hookClass(
            classLoader, "com.tencent.mm.pluginsdk.ui.chat.AppPanel",
            arrayOf("setVisibility", "onAttachedToWindow", "onLayout")
        )
        hookClass(
            classLoader, "com.tencent.mm.pluginsdk.ui.chat.AppGrid",
            arrayOf("onAttachedToWindow")
        )
        Log.i(TAG, "AppPanelModule hooks installed")
    }

    private fun hookClass(classLoader: ClassLoader, name: String, methods: Array<String>) {
        val cls = XposedHelpers.findClassIfExists(name, classLoader) ?: return
        runCatching {
            val hook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val v = param.thisObject as? View ?: return
                    runStyle(v)
                }
            }
            for (m in methods) XposedBridge.hookAllMethods(cls, m, hook)
        }.onFailure { Log.w(TAG, "hook $name failed: ${it.message}") }
    }

    /** 对聊天宿主内已可见的加号面板执行主题化（进入聊天 / 热加载主题时由 ChatPageModule 调用）。 */
    fun applyToHost(activity: Activity, decor: ViewGroup, host: ViewGroup, session: ThemeSession) {
        val panels = ArrayList<View>(2)
        PageScope.collectByClassName(host, "AppPanel", panels, maxDepth = 26)
        for (p in panels) {
            if (p.visibility != View.VISIBLE || p.width <= 0) continue
            runCatching { stylePanel(p, activity, decor, session) }
                .onFailure { Log.w(TAG, "applyToHost stylePanel failed: ${it.message}") }
        }
    }

    /** PreDraw 慢路径（160ms）兜底：聊天可见时由 ChatFooter 定位已弹出的加号面板补刷。 */
    fun refresh(footer: View, activity: Activity, decor: ViewGroup?, session: ThemeSession) {
        val panel = PageScope.findFirstByClassName(footer, "AppPanel", maxDepth = 24) ?: return
        if (panel.visibility != View.VISIBLE || panel.width <= 0) return
        runCatching { stylePanel(panel, activity, decor, session) }
            .onFailure { Log.w(TAG, "refresh stylePanel failed: ${it.message}") }
    }

    /** GuardRegistry 回调：面板表面被微信刷回原生时重挂主题表面。 */
    fun ensureSurface(v: View, activity: Activity?, session: ThemeSession) {
        val cur = v.background
        if (cur is AppPanelSurfaceDrawable) {
            cur.updateSession(session)
            return
        }
        ViewStateBackup.captureBg(v, activity)
        ViewStateBackup.setBackground(v, AppPanelSurfaceDrawable(session), activity)
        v.invalidate()
    }

    /** GuardRegistry 回调：磁贴被微信刷回原生 StateListDrawable 时按记录的 key 重挂主题磁贴。 */
    fun ensureTile(v: View, activity: Activity?, session: ThemeSession) {
        val key = v.getTag(Tags.APP_PANEL_ITEM) as? String ?: ""
        val icon = session.appPanelIcons[key] ?: session.appPanelIcons["default"]
        val want = AppPanelTileDrawable.styleKeyOf(session, key, icon)
        val cur = v.background
        if (cur is AppPanelTileDrawable && cur.styleKey == want) return
        ViewStateBackup.captureBg(v, activity)
        ViewStateBackup.setBackground(v, AppPanelTileDrawable(session, key, icon), activity)
        v.invalidate()
    }

    private fun runStyle(anchor: View) {
        if (!ThemeEngine.isActive()) return
        val panel = findPanel(anchor) ?: return
        if (panel.visibility != View.VISIBLE || panel.width <= 0) return
        val act = ViewStateBackup.findActivity(panel.context) ?: return
        if (!PageScope.isSupportedActivity(act)) return
        val session = ThemeEngine.session ?: return
        val decor = act.window?.decorView as? ViewGroup
        runCatching { stylePanel(panel, act, decor, session) }
            .onFailure { Log.w(TAG, "runStyle failed: ${it.message}") }
    }

    private fun findPanel(v: View): View? {
        var cur: View? = v
        var guard = 0
        while (cur != null && guard < 16) {
            if (cur.javaClass.name.endsWith(".AppPanel")) return cur
            cur = cur.parent as? View
            guard++
        }
        return null
    }

    private fun stylePanel(panel: View, activity: Activity, decor: ViewGroup?, session: ThemeSession) {
        if (styling) return
        styling = true
        try {
            // 1. 外层 AppPanel 的 NinePatchDrawable 底清成透明哨兵，并由哨兵守护
            val rootBg = panel.background
            if (rootBg != null && rootBg !is TransparentSentinelDrawable && rootBg !is AppPanelSurfaceDrawable) {
                ViewStateBackup.setSentinelBg(panel, Color.TRANSPARENT, activity)
            }
            if (decor != null) GuardRegistry.register(decor, panel, GuardRegistry.KIND_TRANSPARENT)

            // 2. 内层中性浅色容器 → 主题玻璃面板表面
            val host = findSurfaceHost(panel)
            if (host != null) {
                val cur = host.background
                if (cur is AppPanelSurfaceDrawable) {
                    cur.updateSession(session)
                } else {
                    ViewStateBackup.captureBg(host, activity)
                    ViewStateBackup.setBackground(host, AppPanelSurfaceDrawable(session), activity)
                    host.invalidate()
                }
                if (decor != null) GuardRegistry.register(decor, host, GuardRegistry.KIND_APP_PANEL)
            }

            // 3. 每页 AppGrid 的图标位（磁贴 + glyph + 资产图标）
            val grids = ArrayList<View>(2)
            PageScope.collectByClassName(panel, "AppGrid", grids, maxDepth = 8)
            var items = 0
            var assetItems = 0
            for (g in grids) {
                if (g !is ViewGroup) continue
                for (i in 0 until g.childCount) {
                    val cell = g.getChildAt(i) ?: continue
                    val glyph = findGlyph(cell, 0) ?: continue
                    val used = styleItem(cell, glyph, i, activity, decor, session)
                    items++
                    if (used) assetItems++
                }
            }
            if (panel.getTag(Tags.APP_PANEL_STYLED) != session.styleKey) {
                panel.setTag(Tags.APP_PANEL_STYLED, session.styleKey)
                Log.i(
                    TAG,
                    "app panel themed: surface=${host?.javaClass?.simpleName ?: "-"} " +
                        "items=$items assetIcons=$assetItems sessionAssets=${session.appPanelIcons.size} size=${panel.width}x${panel.height}"
                )
            }
        } finally {
            styling = false
        }
    }

    /** 找内层带中性浅色背景的容器（原生 ColorDrawable#fff7f7f7 那层 LinearLayout）。 */
    private fun findSurfaceHost(panel: View): View? {
        var result: View? = null
        fun walk(v: View, depth: Int) {
            if (result != null || depth > 4 || v !is ViewGroup) return
            for (i in 0 until v.childCount) {
                if (result != null) return
                val c = v.getChildAt(i) ?: continue
                val n = c.javaClass.name
                if (n.contains("AppGrid") || n.contains("Flipper") || n.contains("DotView")) continue
                val bg = c.background
                if (c is ViewGroup && n.startsWith("android.widget.") && bg != null &&
                    (bg is ColorDrawable || ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = true))
                ) {
                    result = c
                    return
                }
                walk(c, depth + 1)
            }
        }
        walk(panel, 0)
        return result
    }

    private fun findGlyph(v: View, depth: Int): View? {
        if (depth > 10) return null
        if (v.javaClass.name.contains("WeImageView")) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findGlyph(v.getChildAt(i) ?: continue, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findTile(cell: View, glyph: View): View? {
        val gp = glyph.parent as? ViewGroup
        if (gp != null) {
            for (i in 0 until gp.childCount) {
                val c = gp.getChildAt(i) ?: continue
                val n = c.javaClass.name
                if (c is ImageView && !n.contains("WeImageView") && !n.contains("CdnImageView") && c.background != null) {
                    return c
                }
            }
        }
        return findTileRec(cell, 0)
    }

    private fun findTileRec(v: View, depth: Int): View? {
        if (depth > 8) return null
        if (v is ImageView) {
            val n = v.javaClass.name
            if (!n.contains("WeImageView") && !n.contains("CdnImageView") && v.background != null) return v
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findTileRec(v.getChildAt(i) ?: continue, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findLabel(v: View, depth: Int = 0): String? {
        if (depth > 10) return null
        if (v is TextView && v.visibility == View.VISIBLE) {
            val t = v.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && t != "NEW" && t.length <= 12) return t
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findLabel(v.getChildAt(i) ?: continue, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /** 返回 true 表示该项使用了主题包资产图标。 */
    private fun styleItem(
        cell: View,
        glyph: View,
        index: Int,
        activity: Activity,
        decor: ViewGroup?,
        session: ThemeSession
    ): Boolean {
        val label = findLabel(cell)
        val key = label?.let { PanelKeys.keyForLabel(it) } ?: index.toString()
        val icon = session.appPanelIcons[key] ?: session.appPanelIcons["default"]
        val tile = findTile(cell, glyph)

        if (tile != null) {
            val want = AppPanelTileDrawable.styleKeyOf(session, key, icon)
            val cur = tile.background
            if (cur !is AppPanelTileDrawable || cur.styleKey != want) {
                tile.setTag(Tags.APP_PANEL_ITEM, key)
                ViewStateBackup.captureBg(tile, activity)
                ViewStateBackup.setBackground(tile, AppPanelTileDrawable(session, key, icon), activity)
                tile.invalidate()
                if (decor != null) GuardRegistry.register(decor, tile, GuardRegistry.KIND_APP_PANEL_ITEM)
            }
        }

        if (icon != null) {
            // 有主题资产：隐藏原生 glyph，由磁贴绘制资产图标
            if (glyph.visibility != View.INVISIBLE) {
                ViewStateBackup.captureVisibility(glyph, activity)
                glyph.visibility = View.INVISIBLE
            }
            glyph.setTag(Tags.APP_PANEL_GLYPH, "img")
            return true
        }

        // 无主题资产：原生 glyph 染成主题文字色
        val glyphIv = glyph as? ImageView ?: return false
        if (glyph.getTag(Tags.APP_PANEL_GLYPH) == "img") {
            // 之前是资产图标隐藏态，现切回原生 glyph
            glyph.visibility = View.VISIBLE
        }
        val tint = session.textPrimary
        val tintTag = "tint:" + Integer.toHexString(tint)
        val curFilter = glyphIv.colorFilter
        if (glyph.getTag(Tags.APP_PANEL_GLYPH) != tintTag || curFilter == null) {
            ViewStateBackup.captureColorFilter(glyphIv, activity)
            glyphIv.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
            glyph.setTag(Tags.APP_PANEL_GLYPH, tintTag)
            glyph.invalidate()
        }
        return false
    }
}
