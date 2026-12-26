package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.VectorDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * 聊天表情面板（SmileyPanelImpl）主题化模块：
 *  1. 面板底：SmileyPanelImpl 内层根 LinearLayout 挂 [AppPanelSurfaceDrawable]
 *     （壁纸切片 + token `panelColor` 半透色层 + `panelRadius` 顶部圆角 + `panelBorder*` 线框）；
 *  2. 清掉两块原生实底：顶部分类栏下方 View（#F7F7F7）与列表容器 NestedBounceView（#EDEDED）/全宽中性底板
 *     → 透明哨兵并登记 KIND_TRANSPARENT，让壁纸透出来；
 *  3. NestedBounceView 的 foreground 是微信原生顶部黑色渐变阴影（c7z.9.png）→ 换成主题细分割线
 *     [PanelTopDividerDrawable]；
 *  4. 分类栏图标（VectorDrawable）按选中态染 `accent` / `textPrimary`（位图类自定义表情包图标保持原色）；
 *     文案（「最近使用」「所有表情」等）走 [TextStyler] 三阶映射；
 *  5. 选中分类底片：Hook `setSelectedTabBackgroundColor` 把颜色改成 `panelItemColor`，
 *     换主题时重调用一次刷新适配器；
 *  6. 防回弹：表面登记 KIND_APP_PANEL（复用 AppPanelModule.ensureSurface），清底节点 KIND_TRANSPARENT，
 *     图标 KIND_EMOJI_ICON；关闭总开关由 ViewStateBackup 还原背景/ColorFilter。
 *
 * 微信 8.0.81 结构（真机 + APK 类实测）：
 *   SmileyPanelImpl (com.tencent.mm.view.SmileyPanelImpl)
 *     └ LinearLayout                      ← 主题表面（AppPanelSurfaceDrawable）
 *         ├ ConstraintLayout              （SmileyPanelView）
 *         │   ├ View[#fff7f7f7]           ← 分类栏底条（清透明）
 *         │   ├ RecyclerView              ← 分类栏（yr.h1 适配器：图标 ImageView + 选中底片 StateListDrawable）
 *         │   └ WeImageView(隐藏)
 *         └ NestedBounceView[#ededed]     ← 表情列表容器（清透明 + 前景改细线）
 *             └ EmojiPanelGroupView       （RecyclerView：最近使用 / 所有表情 分组与表情网格）
 */
object EmojiPanelModule {
    private const val TAG = "YuTheme"

    /** 防递归：hook 回调内同步改背景可能触发 requestLayout/invalidate，避免重入。 */
    private var styling = false

    private class IconTint(val color: Int, val filter: PorterDuffColorFilter)

    fun install(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClassIfExists("com.tencent.mm.view.SmileyPanelImpl", classLoader)
        if (cls == null) {
            Log.w(TAG, "SmileyPanelImpl not found, emoji panel hooks skipped")
            return
        }
        runCatching {
            XposedBridge.hookAllMethods(cls, "setVisibility", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val panel = param.thisObject as? View ?: return
                    val vis = (param.args.getOrNull(0) as? Int) ?: panel.visibility
                    if (vis == View.VISIBLE && ThemeEngine.isActive()) {
                        runStyle(panel)
                        scheduleRefresh(panel)
                    }
                }
            })

            val relayoutHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runStyle(param.thisObject as? View ?: return)
                }
            }
            for (m in arrayOf("onAttachedToWindow", "onLayout", "onSizeChanged")) {
                XposedBridge.hookAllMethods(cls, m, relayoutHook)
            }

            val bgHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runStyle(param.thisObject as? View ?: return)
                }
            }
            for (m in arrayOf(
                "setPanelBackgroundColor", "setEmojiPanelBackground",
                "setTabBackgroundColor", "setTabBackgroundResource", "setPanelForeground"
            )) {
                XposedBridge.hookAllMethods(cls, m, bgHook)
            }

            // 选中分类底片颜色：WeChat 传入的 Integer 换成主题 panelItemColor
            XposedBridge.hookAllMethods(cls, "setSelectedTabBackgroundColor", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val s = ThemeEngine.session ?: return
                    param.args[0] = Integer.valueOf(selectedTabColor(s))
                }
            })
        }.onFailure { Log.w(TAG, "install SmileyPanelImpl hooks failed: ${it.message}") }
        Log.i(TAG, "EmojiPanelModule hooks installed")
    }

    /** 进入聊天时由 ChatPageModule.applyToHost 调用：对已可见的表情面板立即套主题。 */
    fun applyToHost(activity: Activity, decor: ViewGroup, host: ViewGroup, session: ThemeSession) {
        val panels = ArrayList<View>(2)
        PageScope.collectByClassName(host, "SmileyPanelImpl", panels, maxDepth = 26)
        for (p in panels) {
            if (p.visibility != View.VISIBLE || p.width <= 0 || p.height <= 0) continue
            runCatching { stylePanel(p, activity, decor, session) }
                .onFailure { Log.w(TAG, "applyToHost stylePanel failed: ${it.message}") }
        }
    }

    /** PreDraw 慢路径（160ms）兜底：聊天可见时补刷已展开的表情面板（防止切页/异步 layout 后回弹）。 */
    fun refresh(footer: View, activity: Activity, decor: ViewGroup?, session: ThemeSession) {
        val panel = PageScope.findFirstByClassName(footer, "SmileyPanelImpl", maxDepth = 24) ?: return
        if (panel.visibility != View.VISIBLE || panel.width <= 0 || panel.height <= 0) return
        runCatching { stylePanel(panel, activity, decor, session) }
            .onFailure { Log.w(TAG, "refresh stylePanel failed: ${it.message}") }
    }

    /** GuardRegistry 回调：分类栏 Vector 图标被微信重新绑定时补染主题色。 */
    fun ensureIcon(v: View, activity: Activity?, session: ThemeSession) {
        val iv = v as? ImageView ?: return
        if (iv.drawable !is VectorDrawable) return
        val color = iconColor(iv, session)
        val cur = iv.getTag(Tags.EMOJI_ICON_TINT) as? IconTint
        if (cur != null && cur.color == color && cur.filter === iv.colorFilter) return
        applyIconTint(iv, color, activity, null)
    }

    private fun scheduleRefresh(panel: View) {
        for (delay in longArrayOf(40L, 130L, 260L, 440L)) {
            panel.postDelayed({
                if (ThemeEngine.isActive() && panel.visibility == View.VISIBLE) runStyle(panel)
            }, delay)
        }
    }

    private fun runStyle(panel: View) {
        if (!ThemeEngine.isActive()) return
        if (panel.visibility != View.VISIBLE || panel.width <= 0 || panel.height <= 0) return
        val act = ViewStateBackup.findActivity(panel.context) ?: return
        if (!PageScope.isSupportedActivity(act)) return
        val session = ThemeEngine.session ?: return
        val decor = act.window?.decorView as? ViewGroup
        runCatching { stylePanel(panel, act, decor, session) }
            .onFailure { Log.w(TAG, "runStyle failed: ${it.message}") }
    }

    private fun stylePanel(panel: View, activity: Activity, decor: ViewGroup?, session: ThemeSession) {
        if (styling) return
        styling = true
        try {
            val dp = panel.resources.displayMetrics.density
            val host = findHost(panel)

            // 1. 内层根 LinearLayout 作为主题玻璃表面（壁纸切片 + panelColor + 顶部圆角 + panelBorder）
            val curHostBg = host.background
            if (curHostBg is AppPanelSurfaceDrawable) {
                curHostBg.updateSession(session)
            } else {
                ViewStateBackup.setBackground(host, AppPanelSurfaceDrawable(session), activity)
                host.invalidate()
            }
            if (decor != null) GuardRegistry.register(decor, host, GuardRegistry.KIND_APP_PANEL)

            // 2. 清理全宽中性底板（顶部 #F7F7F7 底条、NestedBounceView #EDEDED、EmojiPanelGroupView 实底）
            var listHost: View? = null
            fun walk(v: View, depth: Int) {
                if (depth > 14) return
                if (v is ImageView || v is TextView || v is android.widget.Button) return
                val n = v.javaClass.name
                if (v === host) {
                    if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
                    return
                }
                val bg = v.background
                val isNestedBounce = n.endsWith(".NestedBounceView")
                val wide = panel.width > 0 &&
                    v.width >= (panel.width * 0.72f).toInt() &&
                    v.height >= (dp * 8f).toInt()
                if (isNestedBounce || (wide && bg != null && ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = true) &&
                        bg !is AppPanelSurfaceDrawable && !ListSurfaceHelper.isOurDrawable(bg))
                ) {
                    if (bg !is TransparentSentinelDrawable) {
                        ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                        v.invalidate()
                    }
                    if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
                    if (isNestedBounce) {
                        listHost = v
                        val fg = v.foreground
                        if (fg is PanelTopDividerDrawable) {
                            fg.updateSession(session)
                        } else {
                            v.foreground = PanelTopDividerDrawable(session)
                        }
                    }
                }
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
                }
            }
            walk(host, 0)

            // 3. 文案（「最近使用」「所有表情」等）按主题三阶色映射
            TextStyler.applyTree(host, activity, session, maxDepth = 16)

            // 4. 分类栏 Vector 图标着色（选中 accent / 未选中 textPrimary；位图表情包图标不动）
            tintIcons(host, activity, decor, session)

            // 4.5 右下角删除键：白色圆角底片 → EmojiDeleteBgDrawable；退格 WeImageView 染 textPrimary
            styleDeleteButton(panel, activity, decor, session)

            // 5. 每个 session 只同步一次：选中底片颜色 + 换主题即时刷新适配器
            if (panel.getTag(Tags.EMOJI_PANEL_STYLED) != session.styleKey) {
                panel.setTag(Tags.EMOJI_PANEL_STYLED, session.styleKey)
                refreshSelectedChip(panel, session)
                Log.i(
                    TAG,
                    "emoji panel themed: list=${listHost?.javaClass?.simpleName ?: "-"} " +
                        "size=${panel.width}x${panel.height} chip=#${Integer.toHexString(selectedTabColor(session))}"
                )
            }
        } finally {
            styling = false
        }
    }

    private fun findHost(panel: View): View {
        if (panel is ViewGroup) {
            for (i in 0 until panel.childCount) {
                val c = panel.getChildAt(i) ?: continue
                if (c is ViewGroup && c.javaClass.name == "android.widget.LinearLayout") return c
            }
            for (i in 0 until panel.childCount) {
                val c = panel.getChildAt(i) ?: continue
                if (c is ViewGroup) return c
            }
        }
        return panel
    }

    private fun tintIcons(root: View, activity: Activity, decor: ViewGroup?, session: ThemeSession) {
        fun walk(v: View, depth: Int) {
            if (depth > 14) return
            if (v is ImageView) {
                if (v.drawable is VectorDrawable) {
                    val color = iconColor(v, session)
                    val cur = v.getTag(Tags.EMOJI_ICON_TINT) as? IconTint
                    if (cur == null || cur.color != color || cur.filter !== v.colorFilter) {
                        applyIconTint(v, color, activity, decor)
                    }
                }
                return
            }
            if (v is TextView) return
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
            }
        }
        walk(root, 0)
    }

    private fun applyIconTint(iv: ImageView, color: Int, activity: Activity?, decor: ViewGroup?) {
        ViewStateBackup.captureColorFilter(iv, activity)
        val filter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        iv.colorFilter = filter
        iv.setTag(Tags.EMOJI_ICON_TINT, IconTint(color, filter))
        if (decor != null) GuardRegistry.register(decor, iv, GuardRegistry.KIND_EMOJI_ICON)
    }

    private fun iconColor(v: View, session: ThemeSession): Int =
        if (isSelectedInRow(v)) session.accentColor else session.textPrimary

    /** 分类项选中态打在 itemView / 内层容器上（图标本身不一定是 selected），向上最多 4 层判断。 */
    private fun isSelectedInRow(v: View): Boolean {
        var cur: View? = v
        var guard = 0
        while (cur != null && guard < 5) {
            if (cur.isSelected) return true
            cur = cur.parent as? View
            guard++
        }
        return false
    }

    private fun selectedTabColor(session: ThemeSession): Int {
        val item = session.panelItemColor
        return if (Color.alpha(item) > 0) item else ThemeSession.withAlpha(session.rimColor, 0x99)
    }

    private fun refreshSelectedChip(panel: View, session: ThemeSession) {
        runCatching {
            val m = panel.javaClass.getMethod("setSelectedTabBackgroundColor", Integer::class.java)
            m.invoke(panel, Integer.valueOf(selectedTabColor(session)))
        }.onFailure { Log.w(TAG, "refresh selected tab chip failed: ${it.message}") }
    }

    // ── 右下角删除键：底片 View（原生 emoji_panel_delete_btn 白圆角 shape）+ 退格 WeImageView（icons_outlined_emoji_del）──────

    private class DeleteViews(val bg: View, val icon: View)

    private val setIconColorCache = HashMap<Class<*>, Method?>()
    private val getIconColorCache = HashMap<Class<*>, Method?>()

    /** GuardRegistry 快路径：删除键底片被微信刷回原生白色 shape 时重挂主题底片。 */
    fun ensureDeleteBg(v: View, activity: Activity, session: ThemeSession) {
        val cur = v.background
        if (cur is EmojiDeleteBgDrawable) {
            cur.updateSession(session)
        } else {
            ViewStateBackup.setBackground(v, EmojiDeleteBgDrawable(session), activity)
            v.invalidate()
        }
    }

    /** GuardRegistry 快路径：删除键退格图标被重设颜色时补回 textPrimary。 */
    fun ensureDeleteIcon(v: View, activity: Activity, session: ThemeSession) {
        styleDeleteIcon(v, session)
    }

    private fun styleDeleteButton(panel: View, activity: Activity, decor: ViewGroup?, session: ThemeSession) {
        val dp = panel.resources.displayMetrics.density
        val pair = findDeleteViews(panel, dp) ?: return
        val bg = pair.bg
        val icon = pair.icon
        val curBg = bg.background
        if (curBg is EmojiDeleteBgDrawable) {
            curBg.updateSession(session)
        } else {
            ViewStateBackup.setBackground(bg, EmojiDeleteBgDrawable(session), activity)
            bg.invalidate()
            Log.i(
                TAG,
                "emoji delete key themed: bg=${bg.javaClass.simpleName} icon=${icon.javaClass.simpleName} " +
                    "size=${bg.width}x${bg.height} iconColor=#${Integer.toHexString(deleteIconColor(session))}"
            )
        }
        bg.setTag(Tags.EMOJI_DELETE_BG, session.styleKey)
        if (decor != null) GuardRegistry.register(decor, bg, GuardRegistry.KIND_EMOJI_DELETE_BG)
        styleDeleteIcon(icon, session)
        if (decor != null) GuardRegistry.register(decor, icon, GuardRegistry.KIND_EMOJI_DELETE_ICON)
    }

    private fun deleteIconColor(session: ThemeSession): Int = session.textPrimary

    private fun styleDeleteIcon(icon: View, session: ThemeSession) {
        val want = deleteIconColor(session)
        val hasSetter = setIconColorMethod(icon) != null
        if (hasSetter) {
            val cur = runCatching { getIconColorMethod(icon)?.invoke(icon) as? Int }.getOrNull()
            if (cur == want && icon.getTag(Tags.EMOJI_DELETE_ICON) == want) return
        } else if (icon.getTag(Tags.EMOJI_DELETE_ICON) == want && (icon as? ImageView)?.colorFilter != null) {
            return
        }
        val applied = hasSetter && runCatching {
            setIconColorMethod(icon)!!.invoke(icon, want)
            true
        }.getOrDefault(false)
        if (!applied) {
            val iv = icon as? ImageView
            if (iv != null) {
                ViewStateBackup.captureColorFilter(iv)
                iv.colorFilter = PorterDuffColorFilter(want, PorterDuff.Mode.SRC_IN)
            }
        }
        icon.setTag(Tags.EMOJI_DELETE_ICON, want)
    }

    private fun setIconColorMethod(v: View): Method? =
        setIconColorCache.getOrPut(v.javaClass) {
            runCatching { v.javaClass.getMethod("setIconColor", Int::class.javaPrimitiveType) }.getOrNull()
        }

    private fun getIconColorMethod(v: View): Method? =
        getIconColorCache.getOrPut(v.javaClass) {
            runCatching { v.javaClass.getMethod("getIconColor") }.getOrNull()
        }

    /**
     * 定位删除键（微信 8.0.81 布局 r/p/a76.xml，位于表情面板右下角）：
     *  - 快速路径：按资源 id（混淆名 id/dce=底片、id/dcd=退格图标）+ 尺寸校验（约 56×44dp）；
     *  - 兜底路径：右下角 56×44dp 左右的 WeImageView，与其同父容器、同矩形的普通 View 作底片。
     */
    private fun findDeleteViews(scope: View, dp: Float): DeleteViews? {
        val minW = (dp * 36f).toInt()
        val maxW = (dp * 80f).toInt()
        val minH = (dp * 28f).toInt()
        val maxH = (dp * 64f).toInt()
        val res = scope.resources
        val pkg = scope.context.packageName
        val bgId = res.getIdentifier("dce", "id", pkg)
        val iconId = res.getIdentifier("dcd", "id", pkg)
        if (bgId != 0 && iconId != 0) {
            val bg = scope.findViewById<View>(bgId)
            val icon = scope.findViewById<View>(iconId)
            if (bg != null && icon != null && bg.width in minW..maxW && bg.height in minH..maxH &&
                icon.width in minW..maxW && icon.height in minH..maxH
            ) {
                return DeleteViews(bg, icon)
            }
        }

        val scopeLoc = IntArray(2)
        scope.getLocationInWindow(scopeLoc)
        val stack = ArrayDeque<View>()
        stack.add(scope)
        var guard = 0
        while (stack.isNotEmpty() && guard < 800) {
            guard++
            val v = stack.removeFirst()
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val c = v.getChildAt(i) ?: continue
                    stack.add(c)
                }
            }
            if (!v.javaClass.name.endsWith("WeImageView")) continue
            if (v.width !in minW..maxW || v.height !in minH..maxH || v.width < 30 * dp || v.height < 24 * dp) continue
            val loc = IntArray(2)
            v.getLocationInWindow(loc)
            val cx = loc[0] - scopeLoc[0] + v.width / 2
            val cy = loc[1] - scopeLoc[1] + v.height / 2
            if (cx < scope.width * 0.6f || cy < scope.height * 0.45f) continue
            val parent = v.parent as? ViewGroup ?: continue
            for (i in 0 until parent.childCount) {
                val s = parent.getChildAt(i) ?: continue
                if (s === v || s is ImageView || s is TextView || s is ViewGroup) continue
                val dW = kotlin.math.abs(s.width - v.width)
                val dH = kotlin.math.abs(s.height - v.height)
                val dL = kotlin.math.abs(s.left - v.left)
                val dT = kotlin.math.abs(s.top - v.top)
                if (dW <= dp * 8f && dH <= dp * 8f && dL <= dp * 8f && dT <= dp * 8f) {
                    return DeleteViews(s, v)
                }
            }
        }
        return null
    }
}
