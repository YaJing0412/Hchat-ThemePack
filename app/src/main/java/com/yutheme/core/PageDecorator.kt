package com.yutheme.core

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.yutheme.R
import com.yutheme.theme.ThemeSession
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * 页面装饰器：按 Weave 的思路工作 ——
 *   1. 往 FrostedContentView / content 第 0 层插背景 View；
 *   2. 顶栏 / 底栏 / 输入栏插入 [GlassBarView] 磨砂玻璃条（底层壁纸切片 + RenderEffect 模糊）；
 *   3. 页面容器 / 列表 / 行用 tag 登记策略，微信再改背景由 [ViewHooks] 直接挡掉（不再每帧守护）；
 *   4. 列表行在 attach / onLayout 时套玻璃卡（[RowStyler]），不再扫全树套卡；
 *   5. 聊天页清 ChattingImageBGView + 结构容器，气泡交给 [BubbleStyler]。
 */
object PageDecorator {
    private const val TAG = "YuTheme"

    private class ActivityState(val activity: Activity) {
        var decorRef: WeakReference<View>? = null
        var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
        var dumped = false
        var resumedAt: Long = 0L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val states = Collections.synchronizedMap(WeakHashMap<Activity, ActivityState>())
    private var refreshScheduled = false
    private var lastScheduledAt = 0L
    private val dumpedClasses = HashSet<String>()

    fun install(app: Application) {
        Log.i(TAG, "page decorator installed on ${app.packageName}")
    }

    fun onActivityResumed(activity: Activity) {
        if (!isSupportedActivity(activity)) return
        val state = states.getOrPut(activity) { ActivityState(activity) }
        state.resumedAt = System.currentTimeMillis()
        attachLayoutListener(activity, state)
        postRefresh(activity, 0L)
        postRefresh(activity, 90L)
        postRefresh(activity, 380L)
        Log.i(TAG, "resume ${activity.javaClass.name} active=${ThemeEngine.isActive()}")
    }

    fun onActivityDestroyed(activity: Activity) {
        val state = states.remove(activity) ?: return
        val decor = state.decorRef?.get()
        val listener = state.layoutListener
        if (decor != null && listener != null) {
            runCatching { decor.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
        }
    }

    fun onThemeChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onThemeChanged() }
            return
        }
        scheduleRefresh("theme")
    }

    /** 合并同帧内的多次触发（切 tab / 页面显示 / layout）。 */
    fun scheduleRefresh(reason: String, delayMs: Long = 0L) {
        if (!ThemeEngine.isActive()) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { scheduleRefresh(reason, delayMs) }
            return
        }
        val now = System.currentTimeMillis()
        if (refreshScheduled) return
        if (delayMs == 0L && now - lastScheduledAt < 60L) {
            // 60ms 内已经刷过，再排一次尾部刷新即可
            refreshScheduled = true
            mainHandler.postDelayed({
                refreshScheduled = false
                lastScheduledAt = System.currentTimeMillis()
                refreshAll("tail:$reason")
            }, 64L)
            return
        }
        refreshScheduled = true
        mainHandler.postDelayed({
            refreshScheduled = false
            lastScheduledAt = System.currentTimeMillis()
            refreshAll(reason)
        }, delayMs)
    }

    private fun attachLayoutListener(activity: Activity, state: ActivityState) {
        val decor = activity.window?.decorView ?: return
        if (state.decorRef?.get() === decor && state.layoutListener != null) return
        val old = state.decorRef?.get()
        val oldListener = state.layoutListener
        if (old != null && oldListener != null) {
            runCatching { old.viewTreeObserver.removeOnGlobalLayoutListener(oldListener) }
        }
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            scheduleRefresh("layout")
        }
        runCatching { decor.viewTreeObserver.addOnGlobalLayoutListener(listener) }
        state.decorRef = WeakReference(decor)
        state.layoutListener = listener
    }

    private fun postRefresh(activity: Activity, delayMs: Long) {
        mainHandler.postDelayed({
            if (activity.isFinishing || activity.isDestroyed) return@postDelayed
            if (!states.containsKey(activity)) return@postDelayed
            runCatching { refresh(activity, "resume+$delayMs") }
                .onFailure { Log.w(TAG, "refresh failed: ${it.message}") }
        }, delayMs)
    }

    private fun refreshAll(reason: String) {
        val snapshot = synchronized(states) { states.keys.toList() }
        for (activity in snapshot) {
            if (activity.isFinishing || activity.isDestroyed) continue
            if (states.containsKey(activity)) {
                runCatching { refresh(activity, reason) }.onFailure { Log.w(TAG, "refresh($reason) failed: ${it.message}") }
            }
        }
    }

    // ── 主流程 ───────────────────────────────────────────────────────────────

    private fun refresh(activity: Activity, reason: String) {
        val session = ThemeEngine.session ?: return
        val t0 = android.os.SystemClock.elapsedRealtimeNanos()
        val decor = activity.window?.decorView ?: return
        if (decor.width <= 0 || decor.height <= 0) return
        val rootW = decor.width
        val rootH = decor.height
        val density = session.density
        ensureWindow(activity, decor, session)

        val chat = isChatActivity(activity) || hasChatView(decor, 0)
        val container = findPageContainer(decor)
        if (container != null) ensureBackground(container, session)

        val counts = Counts()
        decorateTree(decor, decor, session, chat, 0, counts, rootW, rootH, density)
        if (chat) decorateChatExtras(decor, session, rootW, rootH, density)
        // 独立扫一遍：TaskBar 面板藏在 ConversationRecyclerView 的子树里，常规遍历不会进列表内部
        runCatching { sweepHiddenContainers(decor, 0, rootW, density) }
        if (chat) runCatching { ensureChatBottomFill(decor, session) }
        val ms = (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
        if (ms > 3f) Log.i(TAG, "PERF refresh ${activity.javaClass.simpleName} $reason ${"%.1f".format(ms)}ms chat=$chat cleared=${counts.cleared} cards=${counts.cards} bars=${counts.bars} lists=${counts.lists}")
    }

    /** 聊天页导航栏区域（手势条高度）补一块壁纸：微信聊天页这个 44px 带是 #F7F7F7 白条。 */
    private fun ensureChatBottomFill(decor: View, session: ThemeSession) {
        if (decor !is ViewGroup) return
        val insets = decor.rootWindowInsets ?: return
        @Suppress("DEPRECATION")
        val navH = insets.systemWindowInsetBottom
        val existing = decor.getTag(Tags.CHAT_FILL) as? ThemeBackgroundView
        if (navH <= 0) {
            if (existing != null) existing.visibility = View.GONE
            return
        }
        if (existing != null && existing.parent === decor) {
            existing.visibility = View.VISIBLE
            existing.updateSession(session)
            val lp = existing.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && lp.height != navH) {
                lp.height = navH
                existing.layoutParams = lp
            }
            // 必须保持在最顶层
            if (decor.indexOfChild(existing) != decor.childCount - 1) existing.bringToFront()
            return
        }
        val fill = ThemeBackgroundView(decor.context, session)
        fill.setTag(Tags.SKIP, true)
        decor.setTag(Tags.CHAT_FILL, fill)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, navH, android.view.Gravity.BOTTOM)
        decor.addView(fill, lp)
    }

    /** 独立扫描（不进入常规列表/行处理）：隐藏 TaskBar 底部副本 + 清下拉面板里的亮色白块。 */
    private fun sweepHiddenContainers(v: View, depth: Int, rootW: Int, density: Float) {
        if (depth > 40) return
        val name = v.javaClass.name
        if (name.contains("TaskBarContainer")) {
            noteTaskPanel(v)
            if (v is ViewGroup) {
                hideTaskBarBottom(v, 0)
                sanitizeTaskPanel(v, 0)
            }
            return
        }
        if (name.contains("AppBrandDesktopContainerView")) {
            if (v.alpha != 0f) v.alpha = 0f
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                sweepHiddenContainers(v.getChildAt(i) ?: continue, depth + 1, rootW, density)
            }
        }
    }

    private class Counts {
        var cleared = 0
        var cards = 0
        var bars = 0
        var lists = 0
    }

    private fun ensureWindow(activity: Activity, decor: View, session: ThemeSession) {
        val window = activity.window ?: return
        runCatching {
            if (window.statusBarColor != 0) window.statusBarColor = 0
            if (window.navigationBarColor != 0) window.navigationBarColor = 0
            if (Build.VERSION.SDK_INT >= 29) {
                if (window.isStatusBarContrastEnforced) window.isStatusBarContrastEnforced = false
                if (window.isNavigationBarContrastEnforced) window.isNavigationBarContrastEnforced = false
            }
        }
        val cur = decor.background
        if (cur is WallpaperDrawable) {
            if (cur.updateSession(session)) decor.invalidate()
        } else {
            @Suppress("DEPRECATION")
            window.setBackgroundDrawable(WallpaperDrawable(session))
        }
    }

    private fun findPageContainer(decor: View): ViewGroup? {
        var best: ViewGroup? = null
        var bestArea = 0L
        fun walk(v: View, depth: Int) {
            if (depth > 24) return
            if (v is ViewGroup && v.javaClass.name.endsWith("FrostedContentView") && v.isShown) {
                val a = v.width.toLong() * v.height
                if (a > bestArea) {
                    bestArea = a
                    best = v
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
            }
        }
        walk(decor, 0)
        best?.let { return it }
        val content = decor.findViewById<View>(android.R.id.content)
        return content as? ViewGroup
    }

    /** 容器刚 attach 时立刻（同步、在当前帧绘制前）清背景 + 插入壁纸层。 */
    fun onContainerAttached(view: ViewGroup) {
        val session = ThemeEngine.session ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onContainerAttached(view) }
            return
        }
        if (view.getTag(Tags.POLICY) == null) view.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
        if (view.background != null) view.background = null
        ensureBackground(view, session)
    }

    private fun ensureBackground(container: ViewGroup, session: ThemeSession) {
        val existing = container.getTag(Tags.BACKGROUND_VIEW) as? ThemeBackgroundView
        if (existing != null && existing.parent === container) {
            existing.updateSession(session)
            return
        }
        val bg = ThemeBackgroundView(container.context, session)
        bg.setTag(Tags.SKIP, true)
        container.setTag(Tags.BACKGROUND_VIEW, bg)
        val lp = matchParentLp(container)
        try {
            container.addView(bg, 0, lp)
        } catch (t: Throwable) {
            runCatching { container.addView(bg, 0) }
            Log.w(TAG, "add background failed: ${t.message}")
        }
    }

    private fun matchParentLp(parent: ViewGroup): ViewGroup.LayoutParams {
        val w = ViewGroup.LayoutParams.MATCH_PARENT
        val h = ViewGroup.LayoutParams.MATCH_PARENT
        return when (parent) {
            is FrameLayout -> FrameLayout.LayoutParams(w, h)
            is LinearLayout -> LinearLayout.LayoutParams(w, h)
            is RelativeLayout -> RelativeLayout.LayoutParams(w, h)
            else -> ViewGroup.LayoutParams(w, h)
        }
    }

    // ── 树遍历（只在页面出现 / 切 tab / 主题变化时跑，幂等） ────────────────

    private fun decorateTree(
        v: View, decor: View, session: ThemeSession, chat: Boolean,
        depth: Int, counts: Counts, rootW: Int, rootH: Int, density: Float
    ) {
        if (depth > 30 || !v.isShown) return
        if (v is ThemeBackgroundView) return
        if (v !== decor) {
            if (v.getTag(Tags.SKIP) != null) return
            val role = v.getTag(Tags.LIST_ROLE)
            if (role is Int) {
                // 已登记列表：行样式由 attach / onLayout 维护
                if (!chat && role == RowStyler.ROLE_ROWS && ThemeEngine.isActive()) {
                    RowStyler.styleListChildren(v as? ViewGroup ?: return)
                }
                return
            }
            val name = v.javaClass.name

            // 顶部状态栏占位白条（任何子树里的 1080x121 纯色 View，例如微信的 #EDEDED status 占位）：
            // 直接清掉并锁定 CLEAR，微信之后再 setBackgroundColor(白) 也会被拦掉
            if (v !is TextView && v !is ImageView) {
                val bd = v.background
                if (bd is ColorDrawable && Color.alpha(bd.color) > 60 && !chat) {
                    val lum = (Color.red(bd.color) * 0.3f + Color.green(bd.color) * 0.59f + Color.blue(bd.color) * 0.11f) / 255f
                    val rw = if (v.width > 0) v.width else rootW
                    if (lum > 0.72f && rw >= rootW * 0.9f && v.height in 1..(170f * density).toInt() &&
                        relativeY(v, decor) <= 2
                    ) {
                        forceClearBackground(v, clearForeground = true)
                        counts.cleared++
                        return
                    }
                }
            }

            // 下拉任务栏把手 / 小程序桌面容器：隐藏
            if (name.contains("AppBrandDesktopContainerView")) {
                if (v.alpha != 0f) v.alpha = 0f
                return
            }
            if (name.contains("TaskBarBottomView")) {
                if (v.alpha != 0f) v.alpha = 0f
                // TaskBarBottomView 的自绘白条会从「底栏上方那层容器」跑到屏幕顶部露出来（白带/下拉闪的凶手）。
                // 把它的容器链（FrameLayout@2206 → FrameLayout → TaskBarBottomView）整块 INVISIBLE，并锁定。
                var host: View = v
                var up: View? = v
                repeat(2) {
                    val par = up?.parent as? View ?: return@repeat
                    if (par.width >= rootW * 0.9f) {
                        up = par
                        host = par
                    }
                }
                host.setTag(Tags.HIDE_FORCE, true)
                if (v !== host) v.setTag(Tags.HIDE_FORCE, true)
                if (host.visibility != View.INVISIBLE) host.visibility = View.INVISIBLE
                return
            }

            // 下拉小程序面板（TaskBar）：面板本身保留微信原样（深色），
            // 但里面的白色遮罩层（状态栏 #EDEDED 等）会随下拉闪一下白，全部清掉。
            // 注意面板在常态下位于屏幕外（@0,-2022），必须无视 [isShown]/坐标单独处理。
            if (name.contains("TaskBarContainer") || name.contains("TaskBarView") || name.contains("TaskBarSection")) {
                if (v is ViewGroup) {
                    hideTaskBarBottom(v, 0)
                    sanitizeTaskPanel(v, 0)
                }
                return
            }

            // 顶栏：ActionBarContainer → 背景直接换成顶部玻璃 Drawable（Weave 同款），再清掉内部 Toolbar 白底
            if (name == "androidx.appcompat.widget.ActionBarContainer") {
                if (hasAnyText(v)) {
                    ensureBarBackground(v, ViewHooks.POLICY_BAR_TOP, session)
                    if (v is ViewGroup) clearBarDescendants(v, session, 0, 4)
                    counts.bars++
                } else {
                    // 无标题的顶栏（「我」页）：不画玻璃条，让壁纸直接透上来，少一块空条留白
                    forceClearBackground(v, clearForeground = true)
                    counts.cleared++
                }
                return
            }

            // 底栏：LauncherUIBottomTabView → 背景直接换成悬浮胶囊 Drawable，后代底板全清（含顶部那根 1px 黑线）
            if (name.contains("LauncherUIBottomTabView")) {
                ensureBarBackground(v, ViewHooks.POLICY_BAR_BOTTOM, session)
                if (v is ViewGroup) {
                    clearBarDescendants(v, session, 0, 3)
                    runCatching { clearAllDescendantBg(v, 0) }
                }
                counts.bars++
                return
            }

            // 聊天输入栏：ChatFooter → 底部玻璃条（输入框在玻璃条上方）
            if ((name == "com.tencent.mm.pluginsdk.ui.chat.ChatFooter" || name.endsWith(".ChatFooter")) && v is ViewGroup) {
                ensureBarBackground(v, ViewHooks.POLICY_BAR_FOOTER, session)
                clearBarDescendants(v, session, 0, 4)
                counts.bars++
                runCatching { styleChatInput(v, session) }
                return
            }

            // 聊天页壁纸层：清掉微信自己的背景图
            if (name.contains("ChattingImageBGView")) {
                if (v is ImageView && v.drawable != null) v.setImageDrawable(null)
                forceClearBackground(v, clearForeground = false)
                return
            }

            // 结构化容器（FrostedContentView / 页面根 / 滚动容器 / 列表容器 / 聊天结构）
            if (ViewHooks.isStructuralClass(name)) {
                forceClearBackground(v, clearForeground = true)
                if (v is ViewGroup) {
                    if (name.endsWith("FrostedContentView")) {
                        // LauncherUI 的 4 个 tab 各自一个 FrostedContentView（ViewPager 横排），每个都要插背景层
                        ensureBackground(v, session)
                    }
                }
            }

            // 列表：登记为行容器，样式交给 RowStyler（不递归进列表子项）
            if (isThemedList(name) && v is ViewGroup) {
                forceClearBackground(v, clearForeground = true)
                RowStyler.registerList(v, rows = !chat)
                counts.lists++
                if (!chat) RowStyler.styleListChildren(v)
                return
            }

            // 非聊天页：大块不透明底板 / 顶部白条 / 散落行
            if (!chat && v !== decor) {
                val relY = relativeY(v, decor)
                val w = v.width
                val h = v.height
                val bg = v.background
                if (bg != null && isOpaqueSolid(v)) {
                    // 顶部整条（ActionBar 内层 / 我页头部白块等）
                    if (w >= rootW * 0.85f && h <= 270f * density && relY <= 130f * density &&
                        v !is TextView && !looksLikeLooseRow(v, rootW, density)
                    ) {
                        forceClearBackground(v, clearForeground = true)
                        counts.cleared++
                        if (v is ViewGroup) {
                            for (i in 0 until v.childCount) {
                                decorateTree(v.getChildAt(i) ?: continue, decor, session, chat, depth + 1, counts, rootW, rootH, density)
                            }
                        }
                        return
                    }
                    // 顶部细条 / 全宽分隔线
                    if (w >= rootW * 0.8f && h in 1..(16f * density).toInt()) {
                        forceClearBackground(v, clearForeground = false)
                        counts.cleared++
                    } else if (w >= rootW * 0.95f && relY >= rootH - 135f * density && h <= 170f * density) {
                        // 底部导航条底座
                        forceClearBackground(v, clearForeground = true)
                        counts.cleared++
                    } else if (w >= rootW * 0.9f && h >= rootH * 0.5f) {
                        // 整页大白底
                        forceClearBackground(v, clearForeground = true)
                        counts.cleared++
                    } else if (looksLikeLooseRow(v, rootW, density)) {
                        // 设置页 / 我页等散落的白底行：直接当行处理（提示行/胶囊行在 RowStyler 内单独识别）
                        if (v is ViewGroup && !hasVisibleContent(v, 0)) {
                            forceClearBackground(v, clearForeground = false)
                            counts.cleared++
                        } else {
                            RowStyler.styleRow(v)
                            counts.cards++
                        }
                        return
                    }
                } else if (v is ViewGroup && looksLikeLooseRow(v, rootW, density) && bg == null) {
                    // 没背景但符合行尺寸的块（本身透明），跳过
                }
            }
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i) ?: continue
                decorateTree(child, decor, session, chat, depth + 1, counts, rootW, rootH, density)
            }
        }
    }

    private fun decorateChatExtras(decor: View, session: ThemeSession, rootW: Int, rootH: Int, density: Float) {
        // 聊天气泡由 BubbleStyler 通过 View 背景 Hook 处理；这里只兜底清一次非结构白块（消息行不套卡）
        runCatching {
            val chatList = findFirstByClass(decor, "MMChattingListView") ?: return
            chatList.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
            if (chatList.background != null) chatList.background = null
        }
    }

    private fun ensureBarBackground(v: View, policy: Int, session: ThemeSession) {
        if ((v.getTag(Tags.POLICY) as? Int) != policy) v.setTag(Tags.POLICY, policy)
        val style = when (policy) {
            ViewHooks.POLICY_BAR_TOP -> GlassBarDrawable.STYLE_TOP
            ViewHooks.POLICY_BAR_BOTTOM -> GlassBarDrawable.STYLE_BOTTOM
            else -> GlassBarDrawable.STYLE_FOOTER
        }
        val key = session.styleKey + ":bar" + style
        val cur = v.background
        if (cur !is GlassBarDrawable || cur.styleKey != key) {
            v.background = GlassBarDrawable(session, style)
        }
    }

    /** 聊天输入框：清掉白底并把输入框容器换成透明胶囊（和列表卡片同款玻璃）。 */
    private fun styleChatInput(footer: ViewGroup, session: ThemeSession) {
        val boxes = ArrayList<View>()
        fun find(x: View, d: Int) {
            if (d > 8) return
            if (x.javaClass.name.contains("MaxHeightScrollView")) boxes.add(x)
            if (x is ViewGroup) for (i in 0 until x.childCount) find(x.getChildAt(i) ?: continue, d + 1)
        }
        runCatching { find(footer, 0) }
        for (mh in boxes) {
            val box = mh.parent as? ViewGroup ?: continue
            runCatching { clearInnerBackgrounds(mh, 0) }
            // 输入框外框自身也清一遍，再挂上透明玻璃卡
            if (box.getTag(Tags.POLICY) is Int) box.setTag(Tags.POLICY, null)
            if (box.background != null) box.background = null
            box.setTag(Tags.POLICY, ViewHooks.POLICY_CARD)
            val cur = box.background
            if (cur !is GlassCardDrawable) box.background = GlassCardDrawable(session)
        }
    }

    private fun clearInnerBackgrounds(v: View, depth: Int) {
        if (depth > 6) return
        val b = v.background
        if (b != null) {
            val n = b.javaClass.name
            if (!n.contains("GlassCard") && !n.contains("GlassBar") && !n.contains("BubbleDrawable") && !n.contains("Wallpaper")) {
                v.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                v.background = null
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) clearInnerBackgrounds(v.getChildAt(i) ?: continue, depth + 1)
        }
    }

    /** 清掉子树里所有底板背景（底栏 tab 的 NinePatch / 选中态底等），只留图标和文字。 */
    private fun clearAllDescendantBg(group: ViewGroup, depth: Int) {
        if (depth > 5) return
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i) ?: continue
            if (c.background != null && c.background !is GlassBarDrawable) {
                c.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                c.background = null
            }
            if (c is ViewGroup) clearAllDescendantBg(c, depth + 1)
        }
    }

    private fun clearBarDescendants(container: ViewGroup, session: ThemeSession, depth: Int, maxDepth: Int) {
        if (depth > maxDepth) return
        val pw = container.width.takeIf { it > 0 } ?: return
        val ph = container.height.takeIf { it > 0 } ?: return
        for (i in 0 until container.childCount) {
            val c = container.getChildAt(i) ?: continue
            val d = c.background
            if (d != null && d !is GlassCardDrawable && d !is BubbleDrawable && d !is WallpaperDrawable && isOpaqueSolid(c)) {
                if (c.width * 10 >= pw * 5 && c.height * 10 >= ph * 4) {
                    forceClearBackground(c, clearForeground = false)
                }
            }
            if (c is ViewGroup) clearBarDescendants(c, session, depth + 1, maxDepth)
        }
    }

    // ── 工具 ─────────────────────────────────────────────────────────────────

    private fun forceClearBackground(v: View, clearForeground: Boolean) {
        if ((v.getTag(Tags.POLICY) as? Int) != ViewHooks.POLICY_CLEAR) {
            v.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
        }
        if (v.background != null) v.background = null
        if (clearForeground && Build.VERSION.SDK_INT >= 23 && v.foreground != null) v.foreground = null
    }

    private fun isThemedList(name: String): Boolean {
        if (name.contains("Chatting") || name.contains("MMChatting")) return false
        if (name.contains("TaskBar") || name.contains("WeApp")) return false
        if (name.contains("PullDownListView")) return true
        return name.contains("RecyclerView") || name.endsWith("ListView") || name.endsWith("AbsListView")
    }

    private fun looksLikeLooseRow(v: View, rootW: Int, density: Float): Boolean {
        val w = v.width
        val h = v.height
        if (w < rootW * 0.75f) return false
        if (h < 24f * density || h > 150f * density) return false
        val name = v.javaClass.name
        if (name.contains("LinearLayout") && v is ViewGroup && v.childCount == 0) return false
        return true
    }

    /** 在 TaskBar 子树里找到 TaskBarBottomView，把它所在容器链整块 INVISIBLE 并锁定（防白带/下拉闪）。 */
    private fun hideTaskBarBottom(v: View, depth: Int) {
        if (depth > 12) return
        if (v.javaClass.name.contains("TaskBarBottomView")) {
            if (v.alpha != 0f) v.alpha = 0f
            var host: View = v
            var up: View? = v
            repeat(2) {
                val par = up?.parent as? View ?: return@repeat
                if (par.width >= v.rootView.width * 0.9f) {
                    up = par
                    host = par
                }
            }
            host.setTag(Tags.HIDE_FORCE, true)
            v.setTag(Tags.HIDE_FORCE, true)
            if (host.visibility != View.INVISIBLE) host.visibility = View.INVISIBLE
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                hideTaskBarBottom(v.getChildAt(i) ?: continue, depth + 1)
            }
        }
    }

    /** 清掉 TaskBar 面板内的亮色（白/浅灰）不透明底板；深色面板背景保留。 */
    private fun sanitizeTaskPanel(v: View, depth: Int) {
        if (depth > 10) return
        val d = v.background
        if (d != null && d !is GlassCardDrawable && d !is GlassBarDrawable && d !is BubbleDrawable &&
            d !is WallpaperDrawable && isOpaqueSolid(v)
        ) {
            val c = when (d) {
                is ColorDrawable -> d.color
                is GradientDrawable -> d.color?.defaultColor ?: 0
                else -> v.getTag(Tags.PANEL_TINT) as? Int ?: 0
            }
            val lum = if (c != 0) (Color.red(c) * 0.3f + Color.green(c) * 0.59f + Color.blue(c) * 0.11f) / 255f else 0f
            if (lum > 0.62f) {
                forceClearBackground(v, clearForeground = false)
            }
        }
        // 白色圆点/白条 这类不带背景的 View 不动
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                sanitizeTaskPanel(v.getChildAt(i) ?: continue, depth + 1)
            }
        }
    }

    private fun isOpaqueSolid(v: View): Boolean {
        val d = v.background ?: return false
        if (d is GlassBarDrawable) return false
        if (d is ColorDrawable) return Color.alpha(d.color) > 200
        if (d is GradientDrawable) {
            val c = d.color?.defaultColor ?: return false
            return Color.alpha(c) > 200
        }
        val n = d.javaClass.name
        if (n.contains("GlassCard") || n.contains("BubbleDrawable") || n.contains("Wallpaper")) return false
        if (n.contains("ColorDrawable") || n.contains("GradientDrawable")) return false
        if (d is android.graphics.drawable.BitmapDrawable) return false
        // NinePatch / StateList / Ripple / Inset / 自定义 Shape：按不透明底处理
        return v.width >= (40 * v.resources.displayMetrics.density).toInt() &&
            v.height >= (20 * v.resources.displayMetrics.density).toInt()
    }

    /** 子树里是否有非空文本（用来判断顶栏有没有标题）。 */
    private fun hasAnyText(v: View, depth: Int = 0): Boolean {
        if (depth > 4) return false
        if (v is TextView && !v.text.isNullOrBlank()) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (hasAnyText(v.getChildAt(i) ?: continue, depth + 1)) return true
            }
        }
        return false
    }

    private fun hasVisibleContent(v: View, depth: Int): Boolean {
        if (depth > 5) return false
        if (v is TextView) {
            if (!v.text.isNullOrBlank()) return true
            if (v.compoundDrawables.any { it != null }) return true
        }
        if (v is ImageView && v.drawable != null) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (!c.isShown) continue
                if (hasVisibleContent(c, depth + 1)) return true
            }
        }
        return false
    }

    private fun relativeY(v: View, root: View): Int {
        val a = IntArray(2)
        val b = IntArray(2)
        v.getLocationOnScreen(a)
        root.getLocationOnScreen(b)
        return a[1] - b[1]
    }

    private fun findFirstByClass(v: View, keyword: String): View? {
        if (v.javaClass.name.contains(keyword)) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findFirstByClass(v.getChildAt(i) ?: continue, keyword)?.let { return it }
            }
        }
        return null
    }

    private fun hasChatView(v: View, depth: Int): Boolean {
        if (depth > 22 || !v.isShown) return false
        val n = v.javaClass.name
        if (n.contains("ChattingUILayout") || n.contains("MMChattingListView") || n.contains("ChattingScrollLayout")) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (hasChatView(v.getChildAt(i) ?: continue, depth + 1)) return true
            }
        }
        return false
    }

    private fun isChatActivity(activity: Activity): Boolean {
        val n = activity.javaClass.name
        return n.contains(".ui.chatting.ChattingUI")
    }

    private fun isSupportedActivity(activity: Activity): Boolean {
        val n = activity.javaClass.name
        if (!n.startsWith("com.tencent.mm")) return false
        val skip = listOf(
            "WebView", "Pay", "Wallet", "Camera", "Scan", "Login", "Share", "Dialog", "Popup",
            "Floating", "AppBrand", "VoIP", "Voip", "Live", "Video", "Sight", "Picker", "Emoji",
            "ImagePreview", "Record", "Game", "Multitask", "Ext", "Float", "Splash", "Permission",
            "Auth", "Verify", "Guide"
        )
        if (skip.any { n.contains(it) }) return false
        return n == "com.tencent.mm.ui.LauncherUI" ||
            n.contains(".ui.chatting.ChattingUI") ||
            n.contains(".plugin.setting.") ||
            n.contains(".plugin.profile.") ||
            n.contains(".plugin.fts.") ||
            n.contains(".ui.contact.") ||
            n.contains(".ui.mvvm.") ||
            n.contains(".ui.HomeUI") ||
            n.contains(".plugin.sns.") ||
            n.contains("MoreTabUI")
    }

    // ── 调试：首次进入每个页面打一次视图树（class/w×h/bg，最多 6KB） ─────────

    fun dumpAllNow() {
        val snapshot = synchronized(states) { states.keys.toList() }
        for (activity in snapshot) {
            val decor = activity.window?.decorView ?: continue
            runCatching { dumpHits(decor, 110) }
            runCatching { dumpHits(decor, 60) }
            runCatching { dumpTree(activity.javaClass.simpleName + "@" + System.currentTimeMillis() % 100000, decor, 80000) }
        }
    }

    private var taskPanelRef: WeakReference<View>? = null
    private var taskPanelMinTop = Int.MAX_VALUE

    /** 记录下拉面板（TaskBarContainer）的位置，用来判断面板是否被拉出屏幕。 */
    private fun noteTaskPanel(v: View) {
        taskPanelRef = WeakReference(v)
        runCatching {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val y = loc[1]
            if (y < taskPanelMinTop) taskPanelMinTop = y
        }
    }

    /** 下拉小程序面板是否正在展开/已展开（顶栏玻璃条据此变色，避免下拉时闪白）。 */
    fun isTaskPanelShowing(): Boolean {
        val v = taskPanelRef?.get() ?: return false
        if (!v.isAttachedToWindow || taskPanelMinTop == Int.MAX_VALUE) return false
        return try {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            loc[1] > taskPanelMinTop + 8
        } catch (t: Throwable) {
            false
        }
    }

    private var probeHits: MutableList<View> = mutableListOf()
    private var probed: View? = null

    /** 调试探针：把覆盖 (rootW/2, 110) 的可见 View 逐个隐藏，看哪一层消失后白带没了。 */
    fun probe(step: Int, probeY: Int = 110) {
        probed?.let { runCatching { if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE } }
        probed = null
        if (step < 0) return
        if (probeHits.isEmpty()) {
            val snapshot = synchronized(states) { states.keys.toList() }
            for (activity in snapshot) {
                val decor = activity.window?.decorView ?: continue
                val rl = IntArray(2); decor.getLocationOnScreen(rl)
                val x = rl[0] + decor.width / 2; val absY = rl[1] + probeY
                val hit = IntArray(2)
                fun walk(v: View) {
                    if (v.visibility != View.VISIBLE || v.alpha == 0f) return
                    v.getLocationOnScreen(hit)
                    if (x < hit[0] || x >= hit[0] + v.width || absY < hit[1] || absY >= hit[1] + v.height) return
                    probeHits.add(v)
                    if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue)
                }
                walk(decor)
            }
        }
        val v = probeHits.getOrNull(step) ?: return
        v.visibility = View.INVISIBLE
        probed = v
        Log.i(TAG, "PROBE y=$probeY step=$step ${v.javaClass.name}[${v.left},${v.top}] ${v.width}x${v.height} bg=${v.background?.javaClass?.simpleName}")
    }

    /** 列出屏幕 y >= minY 区域内的可见 View（含透明/无背景），带 bg/fg 类型，定位底部色带。 */
    fun dumpBottom(root: View, minY: Int) {
        val loc = IntArray(2)
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        fun walk(v: View, depth: Int) {
            if (depth > 60) return
            v.getLocationOnScreen(loc)
            val top = loc[1] - rl[1]
            val bot = top + v.height
            if (bot <= minY) return
            if (v.visibility == View.VISIBLE && v.alpha > 0f) {
                val bg = v.background
                val bgDesc = when (bg) {
                    null -> "-"
                    is ColorDrawable -> "#" + Integer.toHexString(bg.color)
                    else -> bg.javaClass.name.substringAfterLast('.')
                }
                val fg = if (Build.VERSION.SDK_INT >= 23) v.foreground else null
                val fgDesc = when (fg) {
                    null -> ""
                    is ColorDrawable -> " fg=#" + Integer.toHexString(fg.color)
                    else -> " fg=" + fg.javaClass.name.substringAfterLast('.')
                }
                if (bg != null || fg != null || v is ViewGroup) {
                    Log.i(TAG, "BOT ${"  ".repeat(depth.coerceAtMost(30))}${v.javaClass.name.substringAfterLast('.')}[${loc[0] - rl[0]},$top ${v.width}x${v.height}] bg=$bgDesc$fgDesc el=${v.elevation} z=${v.z}")
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
        }
        runCatching { walk(root, 0) }
    }

    /** 找出子树里所有恰好涂了某种纯色的可见 View（背景/前景都查），用于定位不明色块。 */
    fun findColor(root: View, color: Int) {
        val loc = IntArray(2)
        fun walk(v: View) {
            val bg = v.background
            val fg = if (Build.VERSION.SDK_INT >= 23) v.foreground else null
            val bgHit = bg is ColorDrawable && bg.color == color
            val fgHit = fg is ColorDrawable && fg.color == color
            if (bgHit || fgHit) {
                v.getLocationOnScreen(loc)
                Log.i(TAG, "COLOR #${Integer.toHexString(color)} ${if (bgHit) "bg" else "fg"} vis=${v.visibility} ${v.javaClass.name}[${loc[0]},${loc[1]} ${v.width}x${v.height}]")
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue)
        }
        runCatching { walk(root) }
    }

    /** 找出屏幕点 (rootW/2, y) 处按绘制顺序命中的所有可见 View（定位「是谁在画这层颜色」）。 */
    fun dumpHits(decor: View, y: Int) {
        val rl = IntArray(2)
        decor.getLocationOnScreen(rl)
        val x = rl[0] + decor.width / 2
        val absY = rl[1] + y
        val hit = IntArray(2)
        fun bgDesc(v: View): String {
            val b = v.background
            if (b == null) return "-"
            if (b is ColorDrawable) return "Color#" + Integer.toHexString(b.color)
            return b.javaClass.simpleName
        }
        fun walk(v: View, depth: Int) {
            if (depth > 60 || v.visibility != View.VISIBLE) return
            v.getLocationOnScreen(hit)
            val inside = x >= hit[0] && x < hit[0] + v.width && absY >= hit[1] && absY < hit[1] + v.height
            if (!inside) return
            if (v.alpha != 0f || depth < 3) {
                val fg = if (Build.VERSION.SDK_INT >= 23 && v.foreground != null) " fg=${v.foreground!!.javaClass.simpleName}" else ""
                Log.i(TAG, "HIT y=$y ${"  ".repeat(depth.coerceAtMost(24))}${v.javaClass.name.substringAfterLast('.')}" +
                    "[${hit[0]},${hit[1]} ${v.width}x${v.height}] bg=${bgDesc(v)}$fg a=${v.alpha} z=${v.z} el=${v.elevation}" +
                    (if (v is ViewGroup) " n=${v.childCount}" else "") +
                    (if (v is TextView && !v.text.isNullOrBlank()) " t=\"" + v.text.take(10) + "\"" else ""))
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
            }
        }
        runCatching { walk(decor, 0) }
    }

    private fun dumpTree(actName: String, decor: View, maxChars: Int = 60000) {
        val sb = StringBuilder()
        fun walk(v: View, depth: Int) {
            if (sb.length > maxChars || depth > 22) return
            val bg = v.background
            val bgName = when (bg) {
                null -> "-"
                is ColorDrawable -> "Color#" + Integer.toHexString(bg.color)
                else -> bg.javaClass.simpleName
            }
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            sb.append("  ".repeat(depth.coerceAtMost(24)))
                .append(v.javaClass.name.substringAfterLast('.'))
                .append('[').append(v.width).append('x').append(v.height).append('@')
                .append(loc[0]).append(',').append(loc[1]).append("]/").append(bgName)
            if (v.visibility != View.VISIBLE) sb.append(" vis=").append(v.visibility)
            if (v.alpha != 1f) sb.append(" a=").append(v.alpha)
            if (v is TextView && !v.text.isNullOrBlank()) sb.append("=\"").append(v.text.take(14)).append('"')
            if (v is ViewGroup) sb.append(" n=").append(v.childCount)
            if (v.getTag(Tags.LIST_ROLE) != null) sb.append(" <list").append(v.getTag(Tags.LIST_ROLE)).append('>')
            if (v.getTag(Tags.POLICY) != null) sb.append(" <p").append(v.getTag(Tags.POLICY)).append('>')
            if (v.getTag(Tags.BUBBLE) != null) sb.append(" <b").append(v.getTag(Tags.BUBBLE)).append('>')
            sb.append('\n')
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, depth + 1)
            }
        }
        runCatching { walk(decor, 0) }
        val text = sb.toString()
        // logcat 单条 4KB 左右，拆开打
        var idx = 0
        while (idx < text.length) {
            val end = (idx + 3500).coerceAtMost(text.length)
            Log.i(TAG, "TREE $actName [${idx / 3500 + 1}]:\n" + text.substring(idx, end))
            idx = end
        }
    }
}
