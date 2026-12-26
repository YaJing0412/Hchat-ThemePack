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

            // 下拉任务栏把手 / 小程序桌面容器：隐藏
            if (name.contains("TaskBarBottomView") || name.contains("AppBrandDesktopContainerView")) {
                if (v.alpha != 0f) v.alpha = 0f
                return
            }

            // 顶栏：ActionBarContainer → 背景直接换成顶部玻璃 Drawable（Weave 同款），再清掉内部 Toolbar 白底
            if (name == "androidx.appcompat.widget.ActionBarContainer") {
                ensureBarBackground(v, ViewHooks.POLICY_BAR_TOP, session)
                if (v is ViewGroup) clearBarDescendants(v, session, 0, 4)
                counts.bars++
                return
            }

            // 底栏：LauncherUIBottomTabView → 背景直接换成底部玻璃 Drawable
            if (name.contains("LauncherUIBottomTabView")) {
                ensureBarBackground(v, ViewHooks.POLICY_BAR_BOTTOM, session)
                if (v is ViewGroup) clearBarDescendants(v, session, 0, 3)
                counts.bars++
                return
            }

            // 聊天输入栏：ChatFooter → 底部玻璃条（输入框在玻璃条上方）
            if ((name == "com.tencent.mm.pluginsdk.ui.chat.ChatFooter" || name.endsWith(".ChatFooter")) && v is ViewGroup) {
                ensureBarBackground(v, ViewHooks.POLICY_BAR_BOTTOM, session)
                clearBarDescendants(v, session, 0, 4)
                counts.bars++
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
        val style = if (policy == ViewHooks.POLICY_BAR_TOP) GlassBarDrawable.STYLE_TOP else GlassBarDrawable.STYLE_BOTTOM
        val key = session.styleKey + ":bar" + style
        val cur = v.background
        if (cur !is GlassBarDrawable || cur.styleKey != key) {
            v.background = GlassBarDrawable(session, style)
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

    private fun isOpaqueSolid(v: View): Boolean {
        val d = v.background ?: return false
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
            runCatching { dumpTree(activity.javaClass.simpleName + "@" + System.currentTimeMillis() % 100000, decor, 80000) }
        }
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
            sb.append("  ".repeat(depth.coerceAtMost(8)))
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
