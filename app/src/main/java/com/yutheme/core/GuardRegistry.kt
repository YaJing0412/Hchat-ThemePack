package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.Collections
import java.util.WeakHashMap

/**
 * 轻量哨兵守护中心（对标 DXWeChat 的 barsByDecor + 节流 PreDraw + OnHierarchyChangeListener）：
 *
 * 解决痛点：
 *  1. 0 全局 View.setBackground* Hook、0 全树 OnGlobalLayoutListener 狂扫。
 *  2. 只登记关键结构控件（每页约 10~30 个），OnPreDrawListener 每帧仅做 O(1) 指针类型检查
 *     (`bg !is TransparentSentinelDrawable`)，微信一旦把背景刷回白/灰/黑，当帧绘制前即刻拉回，零闪烁、不回弹。
 *  3. 反射清理（FrostedContentView 关磨砂、BounceView 清色、EdgeToEdge 清系统栏、ChatFooter 同步）
 *     按 160ms 节流执行，几乎零 CPU 占用。
 *  4. 为滚动列表和动态滑层（TestTimeForChatting / SwipeBackLayout / FirstScreenFrameLayout）
 *     包装挂载 OnHierarchyChangeListener（保留微信原有监听），动态新加的列表行与内嵌聊天子视图瞬间净化。
 */
object GuardRegistry {

    const val KIND_TRANSPARENT = 1
    const val KIND_ACTION_BAR = 2
    const val KIND_INPUT_OUTLINE = 3
    const val KIND_HIDDEN = 4
    const val KIND_FROSTED = 5
    const val KIND_EDGE_BAR = 6
    const val KIND_BOUNCE = 7
    const val KIND_WALLPAPER_FROSTED = 8
    const val KIND_BUBBLE = 9
    /** 聊天「+」加号面板的玻璃表面（AppPanelSurfaceDrawable）。 */
    const val KIND_APP_PANEL = 10
    /** 加号面板单个图标磁贴（AppPanelTileDrawable）。 */
    const val KIND_APP_PANEL_ITEM = 11
    /** 通讯录/发现/我 页面列表行图标（AssetIconDrawable 被复用/刷回时重挂）。 */
    const val KIND_PAGE_ICON = 12
    /** 表情面板分类栏 Vector 图标（被微信重新绑定后补染主题色）。 */
    const val KIND_EMOJI_ICON = 13
    /** 表情面板右下角删除键底片（被微信刷回白色圆角 shape 时重挂 EmojiDeleteBgDrawable）。 */
    const val KIND_EMOJI_DELETE_BG = 14
    /** 表情面板右下角删除键退格图标（WeImageView 被重设图标色时补回 textPrimary）。 */
    const val KIND_EMOJI_DELETE_ICON = 15

    private const val SLOW_SYNC_INTERVAL_MS = 160L

    private class Entry(val ref: WeakReference<View>, var kind: Int)

    private class DecorState(
        val activityRef: WeakReference<Activity>,
        val decorRef: WeakReference<ViewGroup>,
        val entries: MutableList<Entry> = ArrayList(24),
        var listener: ViewTreeObserver.OnPreDrawListener? = null,
        var lastSlowSyncMs: Long = 0L,
        var chatWasVisible: Boolean = false,
        var pagerRef: WeakReference<View>? = null,
        var lastPagerScrollX: Int = Int.MIN_VALUE,
        var convListRef: WeakReference<ViewGroup>? = null
    )

    private val statesByDecor: MutableMap<ViewGroup, DecorState> =
        Collections.synchronizedMap(WeakHashMap())

    private val hierarchyListenerField: Field? by lazy {
        runCatching {
            ViewGroup::class.java.getDeclaredField("mOnHierarchyChangeListener").apply {
                isAccessible = true
            }
        }.getOrNull()
    }

    /** 登记某个需要防回弹守护的关键结构控件（去重，不重复添加）。 */
    fun register(decor: ViewGroup?, view: View, kind: Int) {
        if (decor == null) return
        val state = statesByDecor[decor] ?: return
        synchronized(state.entries) {
            val it = state.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                val existing = e.ref.get()
                if (existing == null) {
                    it.remove()
                } else if (existing === view) {
                    e.kind = kind
                    return
                }
            }
            state.entries.add(Entry(WeakReference(view), kind))
        }
    }

    /** 登记首页会话列表引用，供 PreDraw 慢路径 O(1) 检测「新插入的横幅/会话行被微信异步刷回白底」。 */
    fun attachConversationList(decor: ViewGroup?, list: ViewGroup) {
        if (decor == null) return
        val state = statesByDecor[decor] ?: return
        state.convListRef = WeakReference(list)
    }

    /**
     * 检查会话列表顶部前 18 个子项（含十几个 1080x0 占位 Header、「已登录Windows电脑」登录条与首屏会话行）
     * 及其内部前 3 层子容器是否又被微信异步刷回白/灰/黑中性底板，发现即就地秒级拉回透明并补登记哨兵。
     */
    private fun repairRegressedConversationHeaders(state: DecorState, act: Activity, decor: ViewGroup) {
        val list = state.convListRef?.get() ?: return
        if (!list.isAttachedToWindow || list.childCount == 0) return
        val limit = minOf(18, list.childCount)
        for (i in 0 until limit) {
            val row = list.getChildAt(i) ?: continue
            if (row is android.widget.ImageView || ListSurfaceHelper.isProtectedSubtree(row)) continue
            if (hasNeutralBgRecursive(row, depth = 0, maxDepth = 3)) {
                ListSurfaceHelper.sanitizeRow(row, act, decor, guardBannerDepth = true)
            }
        }
    }

    private fun hasNeutralBgRecursive(v: View, depth: Int, maxDepth: Int): Boolean {
        if (depth > maxDepth || ListSurfaceHelper.isProtectedSubtree(v)) return false
        if (v is android.widget.ImageView || v is android.widget.TextView) return false
        val bg = v.background
        if (bg != null && !ListSurfaceHelper.isOurDrawable(bg) &&
            ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = true)
        ) {
            return true
        }
        if (v is ViewGroup && depth < maxDepth) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (hasNeutralBgRecursive(c, depth + 1, maxDepth)) return true
            }
        }
        return false
    }

    /** 在支持页面的 DecorView 上安装一次轻量 PreDraw 守护监听。 */
    fun installOnActivity(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        if (decor.getTag(Tags.DECOR_GUARDED) == true && statesByDecor[decor]?.listener != null) {
            return
        }
        val state = statesByDecor.getOrPut(decor) {
            DecorState(WeakReference(activity), WeakReference(decor))
        }
        if (state.listener != null) return

        val preDraw = ViewTreeObserver.OnPreDrawListener {
            if (!ThemeEngine.isActive()) return@OnPreDrawListener true
            val act = state.activityRef.get()
            val d = state.decorRef.get()
            val session = ThemeEngine.session
            if (act == null || d == null || session == null || act.isFinishing || act.isDestroyed) {
                return@OnPreDrawListener true
            }
            if (!PageScope.isSupportedActivity(act)) return@OnPreDrawListener true

            val now = SystemClock.uptimeMillis()
            val runSlow = (now - state.lastSlowSyncMs) >= SLOW_SYNC_INTERVAL_MS
            if (runSlow) {
                state.lastSlowSyncMs = now
            }

            // 1. 快路径：先在锁内取出活跃控件快照并清理失效弱引用，锁外执行检查，彻底避免重入 CME
            val snapshot = ArrayList<Pair<View, Int>>(24)
            synchronized(state.entries) {
                val it = state.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    val v = entry.ref.get()
                    if (v == null || !v.isAttachedToWindow) {
                        it.remove()
                    } else {
                        snapshot.add(v to entry.kind)
                    }
                }
            }
            for ((v, kind) in snapshot) {
                when (kind) {
                    KIND_TRANSPARENT -> {
                        val bg = v.background
                        if (bg !is TransparentSentinelDrawable || bg.lockedColor != Color.TRANSPARENT) {
                            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, act)
                        }
                    }
                    KIND_FROSTED -> {
                        val bg = v.background
                        if (bg !is TransparentSentinelDrawable) {
                            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, act)
                        }
                        if (runSlow) {
                            PageBackdropModule.disableFrostedOverlay(v)
                        }
                    }
                    KIND_WALLPAPER_FROSTED -> {
                        val bg = v.background
                        if (bg is WallpaperDrawable) {
                            bg.updateSession(session)
                        } else {
                            ViewStateBackup.setBackground(v, WallpaperDrawable(session), act)
                        }
                        if (runSlow) {
                            PageBackdropModule.disableFrostedOverlay(v)
                        }
                    }
                    KIND_EDGE_BAR -> {
                        val bg = v.background
                        if (bg !is TransparentSentinelDrawable) {
                            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, act)
                        }
                        if (runSlow) {
                            PageBackdropModule.clearEdgeToEdgeSystemBars(v, act)
                        }
                    }
                    KIND_BOUNCE -> {
                        val bg = v.background
                        if (bg !is TransparentSentinelDrawable) {
                            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, act)
                        }
                        if (runSlow) {
                            PageBackdropModule.clearBounceViewColors(v)
                        }
                    }
                    KIND_ACTION_BAR -> {
                        PageBackdropModule.enforceActionBarFast(act, v, session)
                    }
                    KIND_INPUT_OUTLINE -> {
                        val bg = v.background
                        if (bg !is InputOutlineDrawable) {
                            ViewStateBackup.setBackground(v, InputOutlineDrawable(session), act)
                        } else {
                            bg.updateSession(session)
                        }
                    }
                    KIND_BUBBLE -> {
                        val bg = v.background
                        if (bg is BubbleDrawable) {
                            bg.updateSession(session)
                        } else {
                            // 微信把背景刷回原生气泡：按记录方向立即重换
                            ChatBubbleModule.restyleFromGuard(v, act, session)
                        }
                    }
                    KIND_APP_PANEL -> {
                        val bg = v.background
                        if (bg is AppPanelSurfaceDrawable) {
                            bg.updateSession(session)
                        } else {
                            AppPanelModule.ensureSurface(v, act, session)
                        }
                    }
                    KIND_APP_PANEL_ITEM -> {
                        AppPanelModule.ensureTile(v, act, session)
                    }
                    KIND_PAGE_ICON -> {
                        PageIconsModule.ensureIcon(v, act, session)
                    }
                    KIND_EMOJI_ICON -> {
                        EmojiPanelModule.ensureIcon(v, act, session)
                    }
                    KIND_EMOJI_DELETE_BG -> {
                        EmojiPanelModule.ensureDeleteBg(v, act, session)
                    }
                    KIND_EMOJI_DELETE_ICON -> {
                        EmojiPanelModule.ensureDeleteIcon(v, act, session)
                    }
                    KIND_HIDDEN -> {
                        val cls = v.javaClass.name
                        if (cls.endsWith(".LauncherUIBottomTabView")) {
                            if (v.alpha != 0f) v.alpha = 0f
                            FloatingBottomBarModule.syncVisibilityFast(v)
                        } else {
                            if (v.alpha != 0f || v.visibility == View.VISIBLE) {
                                ViewStateBackup.hideBackdropView(v, act)
                            }
                        }
                    }
                }
            }

            // 2. 慢路径（每 160ms 至多一次）：守护窗口根壁纸、系统栏、悬浮底栏与内嵌聊天状态
            if (runSlow) {
                runCatching { PageBackdropModule.ensureWindowBackdrop(act, session) }
                runCatching { PageBackdropModule.syncWindowSystemBars(act, session) }
                if (PageScope.isLauncher(act)) {
                    // 监测首页 CustomViewPager 切页（支持点击与左右滑手势），新露出 Tab 自动补扫一次
                    var pager = state.pagerRef?.get()
                    if (pager == null || !pager.isAttachedToWindow) {
                        pager = PageScope.findFirstByClassName(d, "CustomViewPager", maxDepth = 16)
                        if (pager != null) state.pagerRef = WeakReference(pager)
                    }
                    if (pager != null && pager.width > 0) {
                        val sx = pager.scrollX
                        if (state.lastPagerScrollX != Int.MIN_VALUE && sx != state.lastPagerScrollX &&
                            sx % pager.width == 0
                        ) {
                            ThemeEngine.scheduleRefresh(act, "pagerSettled", delayMs = 60L)
                        }
                        state.lastPagerScrollX = sx
                    }

                    val chatHost = PageScope.findVisibleChatHost(d)
                    val chatVisible = chatHost != null
                    if (chatVisible) {
                        if (!state.chatWasVisible) {
                            // 刚刚切入内嵌聊天：立即完整接管聊天层并同步隐藏首页悬浮底栏
                            runCatching { ChatPageModule.applyToHost(act, d, chatHost!!, session) }
                            runCatching { FloatingBottomBarModule.syncQuick(d) }
                        } else {
                            // 聊天保持可见时，确保 ChatFooter 输入条与描边未被切面板/软键盘冲掉
                            runCatching { ChatPageModule.syncFooterQuick(act, d, chatHost!!, session) }
                        }
                    } else if (state.chatWasVisible) {
                        // 刚刚从内嵌聊天返回首页：刷新悬浮底栏与首页顶栏
                        runCatching { FloatingBottomBarModule.syncQuick(d) }
                    }
                    state.chatWasVisible = chatVisible

                    // 微信异步插入/刷新「已登录Windows电脑」等顶部 Header 时会把深层子容器刷回白底，就地秒级拉回透明并补登记
                    if (!chatVisible) {
                        repairRegressedConversationHeaders(state, act, d)
                        runCatching { PageIconsModule.sync(act, d, session) }
                    }
                } else if (PageScope.isChatActivity(act)) {
                    runCatching { ChatPageModule.syncFooterQuick(act, d, d, session) }
                }
            }
            true
        }

        state.listener = preDraw
        decor.setTag(Tags.DECOR_GUARDED, true)
        runCatching { decor.viewTreeObserver.addOnPreDrawListener(preDraw) }
    }

    /** 关闭主题时卸载 DecorView 上的 PreDraw 守护与登记表。 */
    fun detachFromActivity(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        decor.setTag(Tags.DECOR_GUARDED, null)
        val state = statesByDecor.remove(decor) ?: return
        val listener = state.listener
        state.listener = null
        if (listener != null) {
            runCatching {
                val vto = decor.viewTreeObserver
                if (vto.isAlive) vto.removeOnPreDrawListener(listener)
            }
        }
        synchronized(state.entries) { state.entries.clear() }
    }

    /**
     * 给滚动列表（ListView / RecyclerView）挂载 OnHierarchyChangeListener（包裹原监听），
     * 新复用的列表项挂载瞬间即完成底板透明与文字对比度修正。
     */
    fun watchListOnce(decor: ViewGroup, list: ViewGroup, isChatList: Boolean) {
        if (isChatList) return // 聊天气泡列表绝不碰子项
        if (list.getTag(Tags.HIERARCHY_WATCHED) == true) return
        list.setTag(Tags.HIERARCHY_WATCHED, true)

        val prev = getExistingHierarchyListener(list)
        val decorRef = WeakReference(decor)
        val isConvList = ListSurfaceHelper.isConversationListName(list.javaClass.name)
        list.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                prev?.onChildViewAdded(parent, child)
                if (!ThemeEngine.isActive() || child == null) return
                val act = ViewStateBackup.findActivity(child.context)
                if (!PageScope.isSupportedActivity(act)) return
                if (child.javaClass.name.contains("TaskBar")) {
                    if (act != null) HomePagesModule.hideKnownOverlays(child, act, decorRef.get())
                    return
                }
                ListSurfaceHelper.sanitizeRow(child, act, decorRef.get(), guardBannerDepth = isConvList)
                val session = ThemeEngine.session
                if (session != null && act != null) {
                    TextStyler.applyTree(child, act, session, maxDepth = 8)
                }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) {
                prev?.onChildViewRemoved(parent, child)
            }
        })
    }

    /**
     * 给动态覆盖层宿主（TestTimeForChatting / SwipeBackLayout / FirstScreenFrameLayout / CustomViewPager）
     * 挂载 OnHierarchyChangeListener（包裹原监听），新子视图一添加立即净化。
     */
    fun watchOverlayOnce(decor: ViewGroup, container: ViewGroup, isChatContainer: Boolean = false) {
        if (container.getTag(Tags.HIERARCHY_WATCHED) == true) return
        container.setTag(Tags.HIERARCHY_WATCHED, true)

        val prev = getExistingHierarchyListener(container)
        val decorRef = WeakReference(decor)
        container.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                prev?.onChildViewAdded(parent, child)
                if (!ThemeEngine.isActive() || child == null) return
                val act = ViewStateBackup.findActivity(child.context) ?: return
                if (!PageScope.isSupportedActivity(act)) return
                val d = decorRef.get() ?: (act.window?.decorView as? ViewGroup) ?: return
                val session = ThemeEngine.session ?: return
                child.post {
                    if (!ThemeEngine.isActive() || act.isFinishing || act.isDestroyed) return@post
                    if (isChatContainer) {
                        ChatPageModule.applyToHost(act, d, container, session)
                    } else {
                        HomePagesModule.cleanSubtree(child, act, d, session, depth = 1)
                        TextStyler.applyTree(child, act, session, maxDepth = 12)
                    }
                }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) {
                prev?.onChildViewRemoved(parent, child)
            }
        })
    }

    private fun getExistingHierarchyListener(vg: ViewGroup): ViewGroup.OnHierarchyChangeListener? {
        return runCatching {
            hierarchyListenerField?.get(vg) as? ViewGroup.OnHierarchyChangeListener
        }.getOrNull()
    }
}
