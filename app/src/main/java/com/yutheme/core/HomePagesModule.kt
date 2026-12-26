package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.util.Log
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ImageView
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * 全局页面与首页 4 Tab 净化引擎（对标 DXWeChat clearNeutralBackgrounds）。
 *
 * 职责：
 *  1. 覆盖首页 4 Tab（消息 / 通讯录 / 发现 / 我）及所有普通二级页面（设置 / 资料 / 群聊信息 / 朋友圈 / 搜索等）。
 *  2. 统一清理黑白灰中性底板、EdgeToEdgeWrapperLayout/DrawStatusBarFrameLayout 系统栏底色、
 *     FrostedContentView 磨砂遮罩、WeUIBounceViewV2/MMWeUIBounceView 下拉底色，并把关键结构控件
 *     登记到 GuardRegistry，杜绝回弹。
 *  3. 隐藏纯色/紫色动态遮罩（DynamicBgContainer / GradientColorBackgroundView / TaskBarBottomView / StoryMuteView），
 *     保留下拉小程序暗色面板（TaskBarContainer）正常使用。
 *  4. 为滚动列表（AbsListView / RecyclerView）与动态滑层（CustomViewPager / FirstScreenFrameLayout / SwipeBackLayout）
 *     挂载 OnHierarchyChangeListener + 精准 Hook（RecyclerView.onChildAttachedToWindow / AbsListView.obtainView），
 *     新增行与切换后的 Tab 自动透明化与文字对比度修正。
 */
object HomePagesModule {
    private const val TAG = "YuTheme"

    private val ALWAYS_TRANSPARENT_SUFFIXES = arrayOf(
        ".FirstScreenFrameLayout",
        ".CustomViewPager",
        ".WxViewPager",
        ".NestedScrollView",
        ".MainUIView",
        ".ConversationRecyclerView",
        ".ConversationListView",
        ".GradientBackgroundRecyclerView",
        ".TouchableLayout",
        ".PullDownListView",
        ".ProfileDispatchTouchEventLayout",
        ".PinnedHeaderListView",
        ".SwipeBackLayout",
        ".KindaPlatformLayout"
    )

    fun install(classLoader: ClassLoader) {
        hookRecyclerViewChildAttach(classLoader)
        hookAbsListViewObtain(classLoader)
        hookCustomViewPagerChange(classLoader)
        hookHiddenOverlays(classLoader)
        Log.i(TAG, "HomePagesModule hooks installed")
    }

    /** 对任意支持页面（首页 / 设置 / 联系人资料 / 二级页）执行完整净化并建立防回弹守护。 */
    fun apply(activity: Activity, session: ThemeSession) {
        if (!PageScope.isSupportedActivity(activity)) return
        val decor = activity.window?.decorView as? ViewGroup ?: return

        // 从 android.R.id.content（或 decor）开始完整净化
        val content = decor.findViewById<View>(android.R.id.content) ?: decor
        cleanSubtree(content, activity, decor, session, depth = 0)
        hideKnownOverlays(decor, activity, decor)
    }

    /** 递归清理节点树并把关键结构控件登记进 GuardRegistry（也可供 OnHierarchyChangeListener 局部调用）。 */
    fun cleanSubtree(
        v: View,
        activity: Activity,
        decor: ViewGroup,
        session: ThemeSession,
        depth: Int
    ) {
        if (depth > 22) return
        if (v.getTag(Tags.FLOATING_BAR) == true || v.getTag(Tags.BACKGROUND_VIEW) == true) return

        val n = v.javaClass.name

        // 1. 聊天宿主独立交给 ChatPageModule，这里仅挂载子视图监听，绝不误伤气泡
        if (n.endsWith(".TestTimeForChatting")) {
            if (v is ViewGroup) {
                GuardRegistry.watchOverlayOnce(decor, v, isChatContainer = true)
            }
            return
        }
        if (n.endsWith(".ChattingUILayout") || n.endsWith(".ChatFooter") || n.contains("ChattingItem")) {
            return
        }

        // 2. 下拉小程序暗色面板：只藏底部的 TaskBarBottomView，不破坏暗色小程序入口面板
        if (n.contains("TaskBarContainer") || n.contains("TaskBarView")) {
            hideKnownOverlays(v, activity, decor)
            return
        }

        // 3. 纯遮罩层直接压隐并登记防回弹（含其内部 SurfaceView / 子层）
        if (ListSurfaceHelper.isPureBackdropOverlay(n)) {
            hideBackdropRecursive(v, activity, decor)
            return
        }

        // 4. 微信原底栏交由 FloatingBottomBarModule 管理
        if (n.endsWith(".LauncherUIBottomTabView")) {
            return
        }

        // 5. 顶栏 ActionBarContainer 交由 PageBackdropModule 统一样式化与守护
        if (n.contains("ActionBarContainer")) {
            PageBackdropModule.styleActionBar(activity, decor, v, session)
            TextStyler.applyTree(v, activity, session, maxDepth = 8)
            return
        }

        // 6. EdgeToEdgeWrapperLayout / DrawStatusBarFrameLayout 及其子类清系统栏自绘 + 锁 Canvas Paint
        if (PageBackdropModule.isSystemBarScrimLayout(v)) {
            PageBackdropModule.clearEdgeToEdgeSystemBars(v, activity)
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_EDGE_BAR)
        }

        // 7. FrostedContentView 彻底关磨砂 + 铺壁纸（兼容侧滑二级页面与主页面）
        if (n.endsWith(".FrostedContentView")) {
            PageBackdropModule.disableFrostedOverlay(v)
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_FROSTED)
            if (v is ViewGroup) {
                PageBackdropModule.ensureBackgroundView(v, session)
            }
        }

        // 8. 下拉回弹容器
        if (n.endsWith(".MMWeUIBounceView") || n.endsWith(".WeUIBounceViewV2")) {
            PageBackdropModule.clearBounceViewColors(v)
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_BOUNCE)
        }

        // 9. 动态覆盖/滑层/懒加载 Tab 容器挂载 OnHierarchyChangeListener
        if (v is ViewGroup && (
                n.endsWith(".FirstScreenFrameLayout") ||
                    n.endsWith(".SwipeBackLayout") ||
                    n.endsWith(".CustomViewPager") ||
                    n.endsWith(".FrostedContentView") ||
                    n.endsWith(".MMWeUIBounceView") ||
                    n.endsWith(".ProfileDispatchTouchEventLayout") ||
                    n.endsWith(".VASRootLayout") ||
                    n.endsWith(".VASFragmentContainerView")
                )
        ) {
            GuardRegistry.watchOverlayOnce(decor, v, isChatContainer = false)
        }

        // 10. 微信已知关键白/黑底容器强制透明并登记防回弹
        if (ALWAYS_TRANSPARENT_SUFFIXES.any { n.endsWith(it) }) {
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
        }

        // 11. 「我」页 ProfileDispatchTouchEventLayout 下方的空白占位 View 透明化
        if (n.endsWith(".ProfileDispatchTouchEventLayout") && v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i) ?: continue
                if (child.javaClass == View::class.java) {
                    ViewStateBackup.setSentinelBg(child, Color.TRANSPARENT, activity)
                    GuardRegistry.register(decor, child, GuardRegistry.KIND_TRANSPARENT)
                }
            }
        }

        // 12. 滚动列表：清自身背景 + 锁 Canvas Paint + 挂 OnHierarchyChangeListener + 净化现有可见子项
        if (ListSurfaceHelper.isScrollableList(v)) {
            val vg = v as ViewGroup
            val chatList = isChatList(vg)
            ViewStateBackup.setSentinelBg(vg, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, vg, GuardRegistry.KIND_TRANSPARENT)
            if (ListSurfaceHelper.isConversationListName(n) || n.endsWith(".GradientBackgroundRecyclerView")) {
                ViewStateBackup.neutralizeCanvasScrimPaints(vg, activity)
            }
            if (vg is AbsListView) {
                ListSurfaceHelper.cleanAbsListView(vg, activity)
            }
            if (!chatList) {
                GuardRegistry.watchListOnce(decor, vg, isChatList = false)
                val isConvList = ListSurfaceHelper.isConversationListName(n)
                if (isConvList) {
                    GuardRegistry.attachConversationList(decor, vg)
                }
                for (i in 0 until vg.childCount) {
                    val row = vg.getChildAt(i) ?: continue
                    if (row.javaClass.name.contains("TaskBar")) {
                        hideKnownOverlays(row, activity, decor)
                        continue
                    }
                    ListSurfaceHelper.sanitizeRow(
                        row,
                        activity,
                        decor,
                        guardBannerDepth = isConvList && i < 18
                    )
                }
            }
            return
        }

        // 13. 文本控件（空文本大宽底板或全宽分组头中性底板透明化，其余由 TextStyler 统一做对比度）
        val dp = v.resources.displayMetrics.density
        if (v is TextView) {
            val lp = v.layoutParams
            val isMatchWidth = v.width == 0 && lp?.width == ViewGroup.LayoutParams.MATCH_PARENT
            val isEmptySpacer = v.text.isNullOrEmpty() && (v.width > (100 * dp).toInt() || isMatchWidth)
            val isFullWidthBar = v.width >= (240 * dp).toInt() || isMatchWidth
            if ((isEmptySpacer || isFullWidthBar) &&
                ListSurfaceHelper.isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            }
            return
        }

        // 14. 普通 ViewGroup：清理黑白灰中性底板（对大面积/关键容器登记防回弹），递归子项
        // 注：不再对 CustomViewPager 做离屏剪枝，首页仅 4 个 Tab，全扫骨架可彻底避免切到通讯录/我页时漏清！
        if (v is ViewGroup) {
            val minWidthDp = if (n.endsWith(".YogaLayout")) 110f else 150f
            if (ListSurfaceHelper.sanitizeContainerBg(v, activity, allowComplex = depth >= 1, minWidthDp = minWidthDp)) {
                if (v.height > (320 * dp).toInt() ||
                    n.contains("ProfileDispatchTouchEventLayout") ||
                    n.contains("TouchableLayout") ||
                    n.endsWith(".MainUIView") ||
                    n.endsWith(".KindaPlatformLayout")
                ) {
                    GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
                }
            }
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                cleanSubtree(c, activity, decor, session, depth + 1)
            }
        } else if (v is ImageView) {
            // 无图巨型全宽中性底板 ImageView 透明化并防回弹
            val lp = v.layoutParams
            val wideEnough = v.width >= (220 * dp).toInt() ||
                (v.width == 0 && lp?.width == ViewGroup.LayoutParams.MATCH_PARENT)
            val tallEnough = v.height >= (36 * dp).toInt() ||
                (v.height == 0 && lp != null && lp.height >= (36 * dp).toInt())
            if (v.drawable == null && wideEnough && tallEnough &&
                ListSurfaceHelper.isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            }
        } else {
            // 纯占位块 View（白/灰/黑底横条或大块背景占位）
            val lp = v.layoutParams
            val wideEnough = v.width > (140 * dp).toInt() ||
                (v.width == 0 && lp?.width == ViewGroup.LayoutParams.MATCH_PARENT)
            val tallEnough = v.height > (6 * dp).toInt() ||
                (v.height == 0 && lp != null && lp.height > (6 * dp).toInt())
            if (wideEnough && tallEnough &&
                ListSurfaceHelper.isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            }
        }
    }

    fun hideKnownOverlays(root: View, activity: Activity, decor: ViewGroup?) {
        val targets = ArrayList<View>(6)
        PageScope.collectByClassName(root, "TaskBarBottomView", targets, maxDepth = 20)
        PageScope.collectByClassName(root, "StoryMuteView", targets, maxDepth = 16)
        PageScope.collectByClassName(root, "DynamicBgContainer", targets, maxDepth = 16)
        PageScope.collectByClassName(root, "GradientColorBackgroundView", targets, maxDepth = 16)
        for (t in targets) {
            hideBackdropRecursive(t, activity, decor)
        }
    }

    private fun hideBackdropRecursive(v: View, activity: Activity, decor: ViewGroup?) {
        ViewStateBackup.hideBackdropView(v, activity)
        GuardRegistry.register(decor, v, GuardRegistry.KIND_HIDDEN)
        val n = v.javaClass.name
        if (n.endsWith(".TaskBarBottomView")) {
            val parent = v.parent as? ViewGroup
            if (parent != null && parent.childCount <= 2 && parent.height in 1..260) {
                ViewStateBackup.hideBackdropView(parent, activity)
                GuardRegistry.register(decor, parent, GuardRegistry.KIND_HIDDEN)
            }
        }
        if (v is ViewGroup && (n.endsWith(".DynamicBgContainer") || n.endsWith(".GradientColorBackgroundView"))) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (c is SurfaceView || ListSurfaceHelper.isPureBackdropOverlay(c.javaClass.name)) {
                    ViewStateBackup.hideBackdropView(c, activity)
                    GuardRegistry.register(decor, c, GuardRegistry.KIND_HIDDEN)
                }
            }
        }
    }

    // ── 定向精准 Hook（不触碰全局 View 基类）──────────────────────────────────

    private fun hookRecyclerViewChildAttach(classLoader: ClassLoader) {
        val candidates = arrayOf(
            "androidx.recyclerview.widget.RecyclerView",
            "android.support.v7.widget.RecyclerView"
        )
        for (name in candidates) {
            val cls = XposedHelpers.findClassIfExists(name, classLoader) ?: continue
            runCatching {
                XposedBridge.hookAllMethods(cls, "onChildAttachedToWindow", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val rv = param.thisObject as? View ?: return
                        val child = param.args.getOrNull(0) as? View ?: return
                        val act = ViewStateBackup.findActivity(rv.context)
                        if (!PageScope.isSupportedActivity(act)) return
                        if (isChatList(rv)) {
                            runCatching { ChatBubbleModule.onRowAttached(child) }
                            return
                        }
                        val decor = act?.window?.decorView as? ViewGroup
                        if (child.javaClass.name.contains("TaskBar")) {
                            if (act != null) hideKnownOverlays(child, act, decor)
                            return
                        }
                        ListSurfaceHelper.sanitizeRow(child, act, decor)
                        val session = ThemeEngine.session
                        if (session != null && act != null) {
                            TextStyler.applyTree(child, act, session, maxDepth = 8)
                        }
                    }
                })
            }.onFailure { Log.w(TAG, "hook $name.onChildAttachedToWindow failed: ${it.message}") }
        }
    }

    private fun hookAbsListViewObtain(classLoader: ClassLoader) {
        runCatching {
            XposedBridge.hookAllMethods(AbsListView::class.java, "setCacheColorHint", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val list = param.thisObject as? AbsListView ?: return
                    val act = ViewStateBackup.findActivity(list.context)
                    if (!PageScope.isSupportedActivity(act)) return
                    if (param.args.isNotEmpty() && param.args[0] is Int && param.args[0] != 0) {
                        param.args[0] = 0
                    }
                }
            })
            XposedBridge.hookAllMethods(AbsListView::class.java, "obtainView", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val list = param.thisObject as? AbsListView ?: return
                    if (list.getTag(Tags.FLOATING_BAR) == true || list.background is FloatingGlassPopupDrawable) return
                    val row = param.result as? View ?: return
                    val act = ViewStateBackup.findActivity(list.context)
                    if (!PageScope.isSupportedActivity(act)) return
                    if (isChatList(list)) return
                    val decor = act?.window?.decorView as? ViewGroup
                    ListSurfaceHelper.cleanAbsListView(list, act)
                    ListSurfaceHelper.sanitizeRow(row, act, decor)
                    val session = ThemeEngine.session
                    if (session != null && act != null) {
                        TextStyler.applyTree(row, act, session, maxDepth = 8)
                    }
                }
            })
        }.onFailure { Log.w(TAG, "hook AbsListView failed: ${it.message}") }
    }

    /** 切首页 Tab（点击或手势滑动结束）时补扫新露出的 Tab 页面，杜绝切页后「生效一半」。 */
    private fun hookCustomViewPagerChange(classLoader: ClassLoader) {
        val candidates = arrayOf(
            "com.tencent.mm.ui.base.CustomViewPager",
            "com.tencent.mm.ui.mogic.WxViewPager"
        )
        for (name in candidates) {
            val cls = XposedHelpers.findClassIfExists(name, classLoader) ?: continue
            runCatching {
                val hook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val vp = param.thisObject as? View ?: return
                        val act = ViewStateBackup.findActivity(vp.context)
                        if (PageScope.isLauncher(act) && act != null) {
                            ThemeEngine.scheduleRefresh(act, "pagerSwitch", delayMs = 90L)
                        }
                    }
                }
                XposedBridge.hookAllMethods(cls, "setCurrentItem", hook)
                XposedBridge.hookAllMethods(cls, "setScrollState", hook)
            }
        }
    }

    private fun hookHiddenOverlays(classLoader: ClassLoader) {
        val targets = arrayOf(
            "com.tencent.mm.plugin.taskbar.ui.TaskBarBottomView",
            "com.tencent.mm.plugin.story.ui.view.StoryMuteView",
            "com.tencent.mm.plugin.multitask.ui.bg.DynamicBgContainer"
        )
        for (name in targets) {
            val cls = XposedHelpers.findClassIfExists(name, classLoader) ?: continue
            runCatching {
                XposedBridge.hookAllMethods(cls, "setVisibility", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val v = param.thisObject as? View ?: return
                        val act = ViewStateBackup.findActivity(v.context)
                        if (!PageScope.isSupportedActivity(act)) return
                        val vis = param.args.getOrNull(0) as? Int ?: return
                        if (vis == View.VISIBLE) {
                            ViewStateBackup.captureVisibility(v, act)
                            param.args[0] = View.INVISIBLE
                        }
                    }
                })
            }
        }
    }

    private fun isChatList(v: View): Boolean {
        val n = v.javaClass.name
        if (n.contains("Chatting")) return true
        var cur = v.parent as? View
        repeat(6) {
            val c = cur ?: return false
            if (c.javaClass.name.contains("Chatting")) return true
            cur = c.parent as? View
        }
        return false
    }
}
