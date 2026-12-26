package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 页面壁纸底座、磨砂关闭、系统栏透明与顶栏模块（融合 Weave + DXWeChat 稳健机制）。
 *
 * 关键修复：
 *  1. 壁纸同时铺在 DecorView 第 0 子容器（PhoneWindow 根 LinearLayout）+ Window 兜底色，
 *     解决某些二级页面被根子容器纯黑/纯白背景盖住的问题。
 *  2. FrostedContentView 彻底关闭磨砂（setFrostedEnabled(false) + setFrostedColor(0) +
 *     setTopBlurAreaHeight(0) + setBottomBlurAreaHeight(0)），消除上下残留灰/黑磨砂遮罩。
 *  3. EdgeToEdgeWrapperLayout / DrawStatusBarFrameLayout 清理系统栏自绘色并锁掉 Canvas Paint。
 *  4. 系统状态栏/导航栏强制全透，并按主题包壁纸明暗（session.isLightTheme）自动切换亮/暗图标。
 *  5. ActionBarContainer 同时接管 Primary/Stacked 背景，并把所有关键容器登记进 GuardRegistry 防回弹。
 */
object PageBackdropModule {
    private const val TAG = "YuTheme"

    private val frostedMethodsCache = ConcurrentHashMap<Class<*>, List<Pair<Method, Any>>>()
    private val bounceMethodsCache = ConcurrentHashMap<Class<*>, List<Pair<Method, Any>>>()
    private val edgeBarMethodsCache = ConcurrentHashMap<Class<*>, List<Pair<Method, Any>>>()
    private val scrimLayoutClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    private val actionBarPrimaryCache = ConcurrentHashMap<Class<*>, Method?>()
    private val actionBarStackedCache = ConcurrentHashMap<Class<*>, Method?>()

    fun install(classLoader: ClassLoader) {
        hookFrostedContentView(classLoader)
        hookBounceViews(classLoader)
        hookActionBarContainer(classLoader)
        hookPhoneWindowBars()
        Log.i(TAG, "PageBackdropModule hooks installed")
    }

    /** onActivityCreated 阶段抢先铺设窗口壁纸底座，避免页面跳转出现黑屏/白屏闪帧。 */
    fun applyWindowPreFrame(activity: Activity, session: ThemeSession) {
        if (!PageScope.isSupportedActivity(activity)) return
        val window = activity.window ?: return
        applyWindowBackdrop(activity, window, session)
        syncWindowSystemBars(activity, session)
    }

    /** 为支持页面铺设壁纸底座、系统栏透明、磨砂关闭与顶栏。 */
    fun apply(activity: Activity, session: ThemeSession) {
        if (!PageScope.isSupportedActivity(activity)) return
        val window = activity.window ?: return
        val decor = window.decorView as? ViewGroup ?: return

        applyWindowBackdrop(activity, window, session)
        syncWindowSystemBars(activity, session)
        applyContentBackdrops(activity, decor, session)
        applyActionBars(activity, decor, session)
    }

    /** 关闭主题时移除所有 ThemeBackgroundView（原生背景交由 ViewStateBackup 还原）。 */
    fun restore(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        removeBackgroundViews(decor)
    }

    // ── 窗口壁纸与系统栏 ──────────────────────────────────────────────────────

    /** PreDraw 慢路径兜底：确保窗口根子容器的壁纸未被微信刷回纯黑/纯白。 */
    fun ensureWindowBackdrop(activity: Activity, session: ThemeSession) {
        val window = activity.window ?: return
        applyWindowBackdrop(activity, window, session)
    }

    private fun applyWindowBackdrop(activity: Activity, window: Window, session: ThemeSession) {
        ViewStateBackup.captureWindow(activity)
        val decor = window.decorView as? ViewGroup ?: return

        val rootChild0 = if (decor.childCount > 0) decor.getChildAt(0) as? ViewGroup else null
        if (rootChild0 != null) {
            val curBg = rootChild0.background
            if (curBg is WallpaperDrawable) {
                curBg.updateSession(session)
            } else {
                ViewStateBackup.setBackground(rootChild0, WallpaperDrawable(session), activity)
            }
            if (rootChild0.willNotDraw()) {
                rootChild0.setWillNotDraw(false)
            }
            val curWin = decor.background
            if (curWin is WallpaperDrawable || curWin == null ||
                (curWin is ColorDrawable && curWin.color != session.fallbackColor)
            ) {
                window.setBackgroundDrawable(ColorDrawable(session.fallbackColor))
            }
        } else {
            val curWin = decor.background
            if (curWin is WallpaperDrawable) {
                curWin.updateSession(session)
            } else {
                window.setBackgroundDrawable(WallpaperDrawable(session))
            }
            if (decor.willNotDraw()) {
                decor.setWillNotDraw(false)
            }
        }
    }

    /** 强制状态栏/导航栏全透明，并按主题明暗设置亮/暗系统栏图标。 */
    fun syncWindowSystemBars(activity: Activity, session: ThemeSession) {
        runCatching {
            val win = activity.window ?: return
            val decor = win.decorView as? ViewGroup

            val flags = win.attributes?.flags ?: 0
            if ((flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) == 0) {
                win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            }
            @Suppress("DEPRECATION")
            val translucentMask = WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
            if ((flags and translucentMask) != 0) {
                win.clearFlags(translucentMask)
            }

            @Suppress("DEPRECATION")
            if (win.statusBarColor != Color.TRANSPARENT) {
                win.statusBarColor = Color.TRANSPARENT
            }
            @Suppress("DEPRECATION")
            if (win.navigationBarColor != Color.TRANSPARENT) {
                win.navigationBarColor = Color.TRANSPARENT
            }
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && win.navigationBarDividerColor != Color.TRANSPARENT) {
                win.navigationBarDividerColor = Color.TRANSPARENT
            }
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (win.isNavigationBarContrastEnforced) win.isNavigationBarContrastEnforced = false
                if (win.isStatusBarContrastEnforced) win.isStatusBarContrastEnforced = false
            }

            // 隐藏 Android 系统自动注入的状态栏/导航栏纯色背景 View
            val statusBg = decor?.findViewById<View>(android.R.id.statusBarBackground)
            if (statusBg != null) {
                if (statusBg.alpha != 0f) {
                    ViewStateBackup.captureAlpha(statusBg, activity)
                    statusBg.alpha = 0f
                }
                ViewStateBackup.setSentinelBg(statusBg, Color.TRANSPARENT, activity)
            }
            val navBg = decor?.findViewById<View>(android.R.id.navigationBarBackground)
            if (navBg != null) {
                if (navBg.alpha != 0f) {
                    ViewStateBackup.captureAlpha(navBg, activity)
                    navBg.alpha = 0f
                }
                ViewStateBackup.setSentinelBg(navBg, Color.TRANSPARENT, activity)
            }

            // API 30+：浅色壁纸主题用深色状态栏图标，深色壁纸主题用浅色状态栏图标
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val controller = win.insetsController
                if (controller != null) {
                    val lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    val want = if (session.isLightTheme) lightMask else 0
                    if ((controller.systemBarsAppearance and lightMask) != want) {
                        controller.setSystemBarsAppearance(want, lightMask)
                    }
                }
            }
        }
    }

    // ── FrostedContentView / Bounce / EdgeToEdge ──────────────────────────────

    private fun applyContentBackdrops(activity: Activity, decor: ViewGroup, session: ThemeSession) {
        // 先清理位于 android.R.id.content 外层及继承链中的 EdgeToEdgeWrapperLayout / DrawStatusBarFrameLayout 系统栏白/黑自绘条
        val edgeBars = ArrayList<View>(6)
        collectSystemBarScrimLayouts(decor, edgeBars, maxDepth = 14)
        for (eb in edgeBars) {
            if (isInsideChatHost(eb)) continue
            clearEdgeToEdgeSystemBars(eb, activity)
            ViewStateBackup.setSentinelBg(eb, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, eb, GuardRegistry.KIND_EDGE_BAR)
        }

        val frostedList = ArrayList<View>(4)
        PageScope.collectByClassName(decor, "FrostedContentView", frostedList, maxDepth = 18)
        for (v in frostedList) {
            val vg = v as? ViewGroup ?: continue
            // 聊天滑层内的 FrostedContentView 交由 ChatPageModule 直接铺 WallpaperDrawable，不在此覆盖
            if (isInsideChatHost(vg)) continue
            disableFrostedOverlay(vg)
            ViewStateBackup.setSentinelBg(vg, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, vg, GuardRegistry.KIND_FROSTED)
            ensureBackgroundView(vg, session)
        }
        if (frostedList.isEmpty()) {
            val content = decor.findViewById<ViewGroup>(android.R.id.content)
            if (content != null) {
                ViewStateBackup.setSentinelBg(content, Color.TRANSPARENT, activity)
                GuardRegistry.register(decor, content, GuardRegistry.KIND_TRANSPARENT)
                ensureBackgroundView(content, session)
            }
        }
    }

    private fun isInsideChatHost(v: View): Boolean {
        var cur = v.parent as? View
        repeat(6) {
            val c = cur ?: return false
            val n = c.javaClass.name
            if (n.endsWith(".TestTimeForChatting") || n.endsWith(".ChattingUILayout")) return true
            cur = c.parent as? View
        }
        return false
    }

    /**
     * 页面壁纸统一由窗口根容器（decor.childAt(0) 的 WallpaperDrawable）单层提供。
     *
     * 历史教训：此前在每个 FrostedContentView 第 0 层再插一层壁纸 View 重复画「壁纸+底衬」，
     * 一旦热切开关后视图层级变化（页面高度 2149/2400 切换），就会出现「内容区比顶栏多叠一层白色底衬」的
     * 亮度色差（顶部 159 / 内容 189）。这里只负责清掉任何遗留的旧壁纸层，不再新增，
     * 从根上保证整页只有一层壁纸，顶栏切片与内容永远像素一致。
     */
    fun ensureBackgroundView(container: ViewGroup, session: ThemeSession) {
        var i = container.childCount - 1
        while (i >= 0) {
            val child = container.getChildAt(i)
            if (child.getTag(Tags.BACKGROUND_VIEW) == true) {
                runCatching { container.removeViewAt(i) }
            }
            i--
        }
    }

    /** 彻底关闭 FrostedContentView 的磨砂开关、颜色与上下模糊区（静态缓存方法）。 */
    fun disableFrostedOverlay(v: View) {
        val ops = frostedMethodsCache.computeIfAbsent(v.javaClass) { cls ->
            val list = ArrayList<Pair<Method, Any>>(4)
            val specs: List<Triple<String, Class<*>, Any>> = listOf(
                Triple("setFrostedEnabled", Boolean::class.javaPrimitiveType!!, false),
                Triple("setFrostedColor", Int::class.javaPrimitiveType!!, Color.TRANSPARENT),
                Triple("setTopBlurAreaHeight", Int::class.javaPrimitiveType!!, 0),
                Triple("setBottomBlurAreaHeight", Int::class.javaPrimitiveType!!, 0)
            )
            for ((name, type, arg) in specs) {
                runCatching { cls.getMethod(name, type) }.getOrNull()?.let { m ->
                    list.add(m to arg)
                }
            }
            list
        }
        for ((m, arg) in ops) {
            runCatching { m.invoke(v, arg) }
        }
    }

    /** 清理 WeUIBounceViewV2 / MMWeUIBounceView 下拉回弹露出的纯色底板。 */
    fun clearBounceViewColors(v: View) {
        val ops = bounceMethodsCache.computeIfAbsent(v.javaClass) { cls ->
            val list = ArrayList<Pair<Method, Any>>(6)
            for (name in arrayOf(
                "setEnd2StartBgColor", "setStart2EndBgColor", "setBgColor",
                "setStart2EndBgColorByActionBar", "setEnd2StartBgColorByNavigationBar",
                "setMEnd2StartBgColor", "setMStart2EndBgColor"
            )) {
                runCatching { cls.getMethod(name, Int::class.javaPrimitiveType!!) }.getOrNull()?.let { m ->
                    list.add(m to Color.TRANSPARENT)
                }
            }
            list
        }
        for ((m, arg) in ops) {
            runCatching { m.invoke(v, arg) }
        }
    }

    /** 判定控件本身或父类链是否属于微信自绘状态栏/导航栏底色的容器（带类级缓存，O(1)）。 */
    fun isSystemBarScrimLayout(v: View): Boolean {
        val cls = v.javaClass
        if (!cls.name.startsWith("com.tencent.mm.")) return false
        return scrimLayoutClassCache.computeIfAbsent(cls) { c ->
            var cur: Class<*>? = c
            var matched = false
            while (cur != null && cur.name.startsWith("com.tencent.mm.")) {
                val name = cur.name
                if (name.endsWith(".EdgeToEdgeWrapperLayout") ||
                    name.endsWith(".DrawStatusBarFrameLayout") ||
                    name.endsWith(".DrawStatusBarActivityLayout") ||
                    name.endsWith(".ChattingUILayout") ||
                    name.contains("DrawStatusBar")
                ) {
                    matched = true
                    break
                }
                cur = cur.superclass
            }
            if (!matched) {
                matched = runCatching {
                    c.getMethod("setNavigationBarColor", Int::class.javaPrimitiveType!!)
                    true
                }.getOrDefault(false) || runCatching {
                    c.getMethod("setNavigationBarBackgroundColor", Int::class.javaPrimitiveType!!)
                    true
                }.getOrDefault(false)
            }
            matched
        }
    }

    private fun collectSystemBarScrimLayouts(root: View, out: MutableList<View>, maxDepth: Int) {
        fun walk(v: View, depth: Int) {
            if (depth > maxDepth) return
            if (isSystemBarScrimLayout(v)) {
                out.add(v)
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i) ?: continue, depth + 1)
                }
            }
        }
        walk(root, 0)
    }

    /** 清理 EdgeToEdgeWrapperLayout / DrawStatusBarFrameLayout 及其子类自绘状态栏与导航栏底色。 */
    fun clearEdgeToEdgeSystemBars(v: View, activity: Activity?) {
        val ops = edgeBarMethodsCache.computeIfAbsent(v.javaClass) { cls ->
            val list = ArrayList<Pair<Method, Any>>(6)
            val specs: List<Triple<String, Class<*>, Any>> = listOf(
                Triple("setStatusBarColor", Int::class.javaPrimitiveType!!, Color.TRANSPARENT),
                Triple("setNavigationBarBackgroundColor", Int::class.javaPrimitiveType!!, Color.TRANSPARENT),
                Triple("setNavigationBarColor", Int::class.javaPrimitiveType!!, Color.TRANSPARENT),
                Triple("setDisableNavigationBarContrastEnforced", Boolean::class.javaPrimitiveType!!, true)
            )
            for ((name, type, arg) in specs) {
                runCatching { cls.getMethod(name, type) }.getOrNull()?.let { m ->
                    list.add(m to arg)
                }
            }
            list
        }
        for ((m, arg) in ops) {
            runCatching { m.invoke(v, arg) }
        }
        ViewStateBackup.neutralizeCanvasScrimPaints(v, activity)
    }

    private fun removeBackgroundViews(group: ViewGroup) {
        var i = group.childCount - 1
        while (i >= 0) {
            val child = group.getChildAt(i)
            if (child.getTag(Tags.BACKGROUND_VIEW) == true) {
                runCatching { group.removeViewAt(i) }
            } else if (child is ViewGroup) {
                removeBackgroundViews(child)
            }
            i--
        }
    }

    // ── 顶栏 ActionBarContainer ───────────────────────────────────────────────

    private fun applyActionBars(activity: Activity, decor: ViewGroup, session: ThemeSession) {
        val bars = ArrayList<View>(4)
        PageScope.collectByClassName(decor, "ActionBarContainer", bars, maxDepth = 18)
        for (bar in bars) {
            styleActionBar(activity, decor, bar, session)
        }
        val overlays = ArrayList<View>(2)
        PageScope.collectByClassName(decor, "ActionBarOverlayLayout", overlays, maxDepth = 12)
        for (ov in overlays) {
            ViewStateBackup.setSentinelBg(ov, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, ov, GuardRegistry.KIND_TRANSPARENT)
        }
    }

    fun styleActionBar(activity: Activity?, decor: ViewGroup?, bar: View, session: ThemeSession) {
        enforceActionBarFast(activity, bar, session)
        GuardRegistry.register(decor, bar, GuardRegistry.KIND_ACTION_BAR)

        // 清理 ActionBarContainer 内部所有包装容器的中性白/黑底
        if (bar is ViewGroup) {
            clearBarInnerTree(activity, decor, bar, depth = 0)
        }
    }

    /** PreDraw 快路径调用：仅做指针检查，防止微信把 ActionBarContainer 刷回灰/黑条。 */
    fun enforceActionBarFast(activity: Activity?, bar: View, session: ThemeSession) {
        val hasTitle = bar.alpha > 0.05f && hasNonEmptyText(bar, 0)
        if (!hasTitle) {
            val cur = bar.background
            if (cur !is TransparentSentinelDrawable) {
                ViewStateBackup.captureActionBarPrimary(bar, readActionBarPrimary(bar), activity)
                ViewStateBackup.setSentinelBg(bar, Color.TRANSPARENT, activity)
                setActionBarDrawables(bar, TransparentSentinelDrawable(Color.TRANSPARENT))
            }
        } else {
            val cur = bar.background
            if (cur is TopBarWallpaperDrawable) {
                cur.updateSession(session)
            } else {
                val drawable = TopBarWallpaperDrawable(session)
                ViewStateBackup.captureActionBarPrimary(bar, readActionBarPrimary(bar), activity)
                ViewStateBackup.setBackground(bar, drawable, activity)
                setActionBarDrawables(bar, drawable)
            }
        }
    }

    /** 读取 ActionBarContainer 当前的原生 primaryBackground（非我们注入的 Drawable 时返回）。 */
    private fun readActionBarPrimary(bar: View): Drawable? {
        runCatching {
            val f = bar.javaClass.getDeclaredField("mBackground").apply { isAccessible = true }
            val d = f.get(bar) as? Drawable
            if (d != null && !ListSurfaceHelper.isOurDrawable(d)) return d
        }
        // 兼容混淆字段名：扫描 ActionBarContainer 声明的首个非自有 Drawable 字段
        runCatching {
            for (f in bar.javaClass.declaredFields) {
                if (Drawable::class.java.isAssignableFrom(f.type)) {
                    f.isAccessible = true
                    val d = f.get(bar) as? Drawable
                    if (d != null && !ListSurfaceHelper.isOurDrawable(d)) return d
                }
            }
        }
        return null
    }

    private fun setActionBarDrawables(bar: View, primary: Drawable) {
        val cls = bar.javaClass
        val setPrimary = actionBarPrimaryCache.computeIfAbsent(cls) { c ->
            runCatching { c.getMethod("setPrimaryBackground", Drawable::class.java) }.getOrNull()
        }
        val setStacked = actionBarStackedCache.computeIfAbsent(cls) { c ->
            runCatching { c.getMethod("setStackedBackground", Drawable::class.java) }.getOrNull()
        }
        runCatching { setPrimary?.invoke(bar, primary) }
        runCatching { setStacked?.invoke(bar, null) }
    }

    private fun clearBarInnerTree(activity: Activity?, decor: ViewGroup?, v: View, depth: Int) {
        if (depth > 8) return
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (c is ViewGroup) {
                    val bg = c.background
                    if (bg != null && bg !is TransparentSentinelDrawable &&
                        ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = true)
                    ) {
                        ViewStateBackup.setSentinelBg(c, Color.TRANSPARENT, activity)
                        GuardRegistry.register(decor, c, GuardRegistry.KIND_TRANSPARENT)
                    }
                    clearBarInnerTree(activity, decor, c, depth + 1)
                } else if (c !is android.widget.ImageView && c !is TextView) {
                    val bg = c.background
                    if (bg != null && ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = true)) {
                        ViewStateBackup.setSentinelBg(c, Color.TRANSPARENT, activity)
                        GuardRegistry.register(decor, c, GuardRegistry.KIND_TRANSPARENT)
                    }
                }
            }
        }
    }

    private fun hasNonEmptyText(v: View, depth: Int): Boolean {
        if (depth > 8) return false
        if (v.visibility != View.VISIBLE || v.alpha <= 0.05f) return false
        if (v is TextView && !v.text.isNullOrBlank()) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (hasNonEmptyText(v.getChildAt(i) ?: continue, depth + 1)) return true
            }
        }
        return false
    }

    // ── 定向精准 Hook（不触碰全局 View 基类）──────────────────────────────────

    private fun hookFrostedContentView(classLoader: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.tencent.mm.ui.FrostedContentView", classLoader
            ) ?: return
            XposedBridge.hookAllMethods(cls, "setFrostedColor", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val v = param.thisObject as? View ?: return
                    if (!PageScope.isSupportedActivity(ViewStateBackup.findActivity(v.context))) return
                    if (param.args.isNotEmpty() && param.args[0] is Int) {
                        param.args[0] = Color.TRANSPARENT
                    }
                }
            })
            XposedBridge.hookAllMethods(cls, "setFrostedEnabled", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val v = param.thisObject as? View ?: return
                    if (!PageScope.isSupportedActivity(ViewStateBackup.findActivity(v.context))) return
                    if (param.args.isNotEmpty() && param.args[0] is Boolean && param.args[0] == true) {
                        param.args[0] = false
                    }
                }
            })
        }.onFailure { Log.w(TAG, "hook FrostedContentView failed: ${it.message}") }
    }

    private fun hookBounceViews(classLoader: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.tencent.mm.ui.widget.pulldown.WeUIBounceViewV2", classLoader
            )
            if (cls != null) {
                val hook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val v = param.thisObject as? View ?: return
                        if (!PageScope.isSupportedActivity(ViewStateBackup.findActivity(v.context))) return
                        for (i in param.args.indices) {
                            if (param.args[i] is Int) param.args[i] = Color.TRANSPARENT
                        }
                    }
                }
                for (m in arrayOf(
                    "setEnd2StartBgColor", "setBgColor", "setStart2EndBgColorByActionBar",
                    "setEnd2StartBgColorByNavigationBar", "setStart2EndBgColor"
                )) {
                    XposedBridge.hookAllMethods(cls, m, hook)
                }
            }

            val cls2 = XposedHelpers.findClassIfExists(
                "com.tencent.mm.ui.widget.pulldown.MMWeUIBounceView", classLoader
            )
            if (cls2 != null) {
                val hook2 = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val v = param.thisObject as? View ?: return
                        if (!PageScope.isSupportedActivity(ViewStateBackup.findActivity(v.context))) return
                        for (i in param.args.indices) {
                            when (param.args[i]) {
                                is Int -> param.args[i] = Color.TRANSPARENT
                                is Drawable -> param.args[i] = TransparentSentinelDrawable(Color.TRANSPARENT)
                            }
                        }
                    }
                }
                for (m in arrayOf(
                    "setMEnd2StartBg", "setMStart2EndBg",
                    "setMEnd2StartBgColor", "setMStart2EndBgColor"
                )) {
                    XposedBridge.hookAllMethods(cls2, m, hook2)
                }
            }
        }.onFailure { Log.w(TAG, "hook bounce views failed: ${it.message}") }
    }

    private fun hookActionBarContainer(classLoader: ClassLoader) {
        val candidates = arrayOf(
            "androidx.appcompat.widget.ActionBarContainer",
            "android.support.v7.widget.ActionBarContainer"
        )
        for (name in candidates) {
            val cls = XposedHelpers.findClassIfExists(name, classLoader) ?: continue
            runCatching {
                XposedBridge.hookAllMethods(cls, "setPrimaryBackground", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val session = ThemeEngine.session ?: return
                        val bar = param.thisObject as? View ?: return
                        val act = ViewStateBackup.findActivity(bar.context)
                        if (!PageScope.isSupportedActivity(act)) return
                        val incoming = param.args.getOrNull(0)
                        if (incoming is TopBarWallpaperDrawable || incoming is TransparentSentinelDrawable) return
                        ViewStateBackup.captureBg(bar, act)
                        ViewStateBackup.captureActionBarPrimary(bar, incoming as? Drawable, act)
                        param.args[0] = if (bar.alpha <= 0.05f || !hasNonEmptyText(bar, 0)) {
                            TransparentSentinelDrawable(Color.TRANSPARENT)
                        } else {
                            TopBarWallpaperDrawable(session)
                        }
                    }
                })
            }.onFailure { Log.w(TAG, "hook ActionBarContainer failed: ${it.message}") }
        }
    }

    private fun hookPhoneWindowBars() {
        runCatching {
            val cls = XposedHelpers.findClass("com.android.internal.policy.PhoneWindow", null)
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val win = param.thisObject as? Window ?: return
                    val act = ViewStateBackup.findActivity(win.context)
                    if (!PageScope.isSupportedActivity(act)) return
                    val color = param.args.getOrNull(0) as? Int ?: return
                    if (color != Color.TRANSPARENT) {
                        param.args[0] = Color.TRANSPARENT
                    }
                }
            }
            XposedBridge.hookAllMethods(cls, "setStatusBarColor", hook)
            XposedBridge.hookAllMethods(cls, "setNavigationBarColor", hook)
        }.onFailure { Log.w(TAG, "hook PhoneWindow bars failed: ${it.message}") }
    }
}
