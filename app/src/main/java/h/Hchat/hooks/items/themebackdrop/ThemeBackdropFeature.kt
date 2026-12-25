package h.Hchat.hooks.items.themebackdrop

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.theme.HchatThemeAssets
import h.Hchat.ui.theme.HchatThemeStore
import java.io.File
import java.lang.ref.WeakReference

/**
 * 主题背景层：把主题包 `assets.chatBackground` 壁纸铺到整个应用（窗口层），
 * 再逐页清掉微信的不透明底色，让壁纸透出来；列表行套主题定义磨砂玻璃卡片。
 *
 * 思路来自 lexin（8.0.80 实测）：
 *  - 壁纸只画在不滚动的 Window 背景上（TopBandDrawable 同款做法），滚动层全部透明，避免下拉错位；
 *  - 页面容器（LayoutListenerView / MMWeUIBounceView / NestedScrollView / 列表）背景清空；
 *  - 列表行加左右内缩 + 行距 + 半透明圆角卡片，行内盖住整行的底板一并清掉；
 *  - 聊天页只清结构容器 + ChattingImageBGView，不给消息行套卡片。
 *
 * 纯主题驱动：颜色/圆角取主题 token（backdropCard / backdropBar / radiusCard / spaceCardGap）。
 */
class ThemeBackdropFeature : BaseFeature() {
    private var runtime: ThemeBackdropRuntime? = null

    override fun featureId(): String = ID

    override fun name(): String = "主题背景与玻璃卡片"

    override fun onFeatureInstall(context: FeatureContext) {
        runtime = ThemeBackdropRuntime(context).also { it.install() }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        runtime?.destroy()
        runtime = null
    }

    companion object {
        const val ID = "theme_backdrop"
    }
}

private class ThemeBackdropRuntime(context: FeatureContext) {

    private val appContext: Context = context.hostContext().applicationContext ?: context.hostContext()
    private val application = appContext as? Application
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = appContext.resources.displayMetrics.density
    private var active = true

    private var currentActivity: WeakReference<Activity>? = null
    private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var scrollListener: ViewTreeObserver.OnScrollChangedListener? = null
    private var listenerDecor: WeakReference<View>? = null
    private var lastLayoutApply = 0L
    private var lastScrollApply = 0L
    private var applying = false

    private var cachedBitmap: Bitmap? = null
    private var cachedPath: String? = null
    private var cachedModified = -1L
    private var cachedThemeKey: String? = null
    private var lastBgKey: String? = null
    private var lastLogSig: String? = null
    private var missingLogged = false

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) {
            onResumed(activity, "resume")
        }

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) {
            if (currentActivity?.get() === activity) removeListener()
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            if (currentActivity?.get() === activity) {
                currentActivity = null
                removeListener()
            }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!active) return@OnSharedPreferenceChangeListener
        mainHandler.post {
            if (!active) return@post
            cachedBitmap = null
            cachedPath = null
            cachedThemeKey = null
            lastBgKey = null
            val activity = currentActivity?.get() ?: return@post
            postApply(activity, 180L)
        }
    }

    private val themePrefs: SharedPreferences
        get() = HchatStorage.preferences(appContext, HchatThemeStore.PREFS_NAME)

    fun install() {
        if (application == null) {
            Log.i(TAG, "install failed: application is null")
            return
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        // 冷启动时模块挂载可能晚于 LauncherUI.onResume，只靠生命周期回调会收不到首次 resume（v8 实测），
        // 这里同时直接 hook Activity.onResume，并在安装后主动探测当前前台 Activity。
        runCatching {
            XposedBridge.hookAllMethods(Activity::class.java, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    onResumed(act, "hook")
                }
            })
        }.onFailure { Log.i(TAG, "hook onResume failed: ${it.message}") }
        runCatching { themePrefs.registerOnSharedPreferenceChangeListener(prefsListener) }
        Log.i(TAG, "installed")
        mainHandler.postDelayed(ticker, 1200L)
        mainHandler.postDelayed({ probeTopActivity(0) }, 500L)
        mainHandler.postDelayed({ probeTopActivity(0) }, 1800L)
        mainHandler.postDelayed({ probeTopActivity(0) }, 3500L)
    }

    /** 周期性自愈：RecyclerView 复用的行、晚绑定的 header 会被微信重置背景，不滚动时也要补回来。 */
    private val ticker = object : Runnable {
        override fun run() {
            if (!active) return
            val act = currentActivity?.get()
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                runCatching { applyNow(act) }
            }
            mainHandler.postDelayed(this, 900L)
        }
    }

    private fun onResumed(activity: Activity, from: String) {
        if (!active) return
        if (!isSupportedActivity(activity)) {
            Log.i(TAG, "skip activity=${activity.javaClass.name}")
            return
        }
        currentActivity = WeakReference(activity)
        Log.i(TAG, "$from ${activity.javaClass.name}")
        postApply(activity, 80L)
        postApply(activity, 300L)
        postApply(activity, 800L)
        postApply(activity, 1600L)
    }

    /** 反射 ActivityThread.mActivities 找到当前未销毁的 Activity（模块晚挂载时兜底）。 */
    private fun probeTopActivity(attempt: Int) {
        if (!active || attempt > 6) return
        try {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null) ?: return
            val f = at.getDeclaredField("mActivities")
            f.isAccessible = true
            val map = f.get(thread) as? Map<*, *> ?: return
            var picked: Activity? = null
            for (record in map.values) {
                if (record == null) continue
                val rf = record.javaClass.getDeclaredField("activity")
                rf.isAccessible = true
                val act = rf.get(record) as? Activity ?: continue
                if (act.isFinishing || act.isDestroyed) continue
                if (!isSupportedActivity(act)) continue
                picked = act
                break
            }
            if (picked != null) {
                currentActivity = WeakReference(picked)
                Log.i(TAG, "probe ${picked.javaClass.name}")
                postApply(picked, 60L)
            } else {
                mainHandler.postDelayed({ probeTopActivity(attempt + 1) }, 500L)
            }
        } catch (t: Throwable) {
            Log.i(TAG, "probe failed: ${t.message}")
        }
    }

    fun destroy() {
        active = false
        removeListener()
        runCatching { application?.unregisterActivityLifecycleCallbacks(callbacks) }
        runCatching { themePrefs.unregisterOnSharedPreferenceChangeListener(prefsListener) }
        mainHandler.removeCallbacksAndMessages(null)
        cachedBitmap = null
    }

    private fun postApply(activity: Activity, delayMs: Long) {
        mainHandler.postDelayed({
            if (!active || activity.isFinishing || activity.isDestroyed) return@postDelayed
            if (currentActivity?.get() !== activity) return@postDelayed
            runCatching { applyNow(activity) }.onFailure { Log.i(TAG, "apply failed: ${it.message}") }
        }, delayMs)
    }

    private fun isSupportedActivity(activity: Activity): Boolean {
        val n = activity.javaClass.name
        if (!n.startsWith("com.tencent.mm")) return false
        val skip = listOf(
            "WebView", "Pay", "Wallet", "Camera", "Scan", "Login", "Share", "Dialog", "Popup",
            "Floating", "AppBrand", "VoIP", "Voip", "Live", "Video", "Sight", "Picker", "Emoji",
            "ImagePreview", "Record", "Game", "Multitask", "Ext", "Float"
        )
        if (skip.any { n.contains(it) }) return false
        // 主动白名单：主界面、会话页、设置/资料/搜索/联系人等列表型页面
        return n == "com.tencent.mm.ui.LauncherUI" ||
            n.contains(".ui.chatting.ChattingUI") ||
            n.contains(".plugin.setting.") ||
            n.contains(".plugin.profile.") ||
            n.contains(".plugin.fts.") ||
            n.contains(".ui.contact.") ||
            n.contains(".ui.mvvm.") ||
            n.contains(".ui.HomeUI")
    }

    private fun isNight(): Boolean {
        val mode = appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isChatActivity(activity: Activity): Boolean {
        val n = activity.javaClass.name
        return n.contains(".ui.chatting.") && !n.contains("ChattingUI\$")
    }

    private class Counts {
        var cleared = 0
        var cards = 0
        var bars = 0
    }

    private class State(
        val bitmap: Bitmap,
        val sw: Int,
        val sh: Int,
        val density: Float,
        val cardColor: Int,
        val barColor: Int,
        val cornerPx: Float,
        val insetPx: Int,
        val gapPx: Int,
        val minRowH: Int,
        val barKey: String,
        val counts: Counts
    ) {
        var budget = 2600

        fun dp(value: Float): Int = (value * density).toInt()

        val cardKey: String = "card:" + Integer.toHexString(cardColor) + ":" + cornerPx.toInt()
    }

    private fun applyNow(activity: Activity) {
        if (!active || applying) return
        val decor = activity.window?.decorView ?: return
        if (decor.width <= 0 || decor.height <= 0) return
        attachListener(activity)
        val bitmap = resolveBitmap() ?: run {
            if (!missingLogged) {
                missingLogged = true
                val night = isNight()
                val theme = HchatThemeStore.current(appContext, night)
                Log.i(TAG, "no wallpaper: pack=${theme.packId} asset=${theme.asset("chatBackground")}")
            }
            return
        }
        applying = true
        try {
            val night = isNight()
            val theme = HchatThemeStore.current(appContext, night)
            val cardColor = theme.color("backdropCard")
            val barColor = theme.color("backdropBar")
            val cornerPx = theme.dp("radiusCard") * density
            val gap = theme.dp("spaceCardGap").toInt().let { if (it <= 0) 8 else it }
            val inset = 10
            val sw = appContext.resources.displayMetrics.widthPixels
            val sh = appContext.resources.displayMetrics.heightPixels

            val bgKey = (cachedPath ?: "") + "|" + cachedModified + "|" + sw + "x" + sh
            if (lastBgKey != bgKey || decor.background !is BackdropDrawable) {
                @Suppress("DEPRECATION")
                activity.window?.setBackgroundDrawable(BackdropDrawable(bitmap))
                lastBgKey = bgKey
            }

            val counts = Counts()
            val state = State(
                bitmap = bitmap,
                sw = sw,
                sh = sh,
                density = density,
                cardColor = cardColor,
                barColor = barColor,
                cornerPx = cornerPx,
                insetPx = (inset * density).toInt(),
                gapPx = (gap * density).toInt(),
                minRowH = (26 * density).toInt(),
                barKey = "card:" + Integer.toHexString(barColor) + ":" + cornerPx.toInt(),
                counts = counts
            )
            if (isChatActivity(activity) || hasChatView(decor, 0)) {
                processChat(decor, 0, state)
            } else {
                processPages(decor, 0, state)
            }
            if (dumpDiag && activity.javaClass.name == "com.tencent.mm.ui.LauncherUI") {
                dumpDiag = false
                runCatching { dumpBars(decor, state) }
            }
            val nowMs = System.currentTimeMillis()
            if (activity.javaClass.name == "com.tencent.mm.ui.LauncherUI" && nowMs - lastHitDump > 4000L) {
                lastHitDump = nowMs
                runCatching { dumpHits(decor, 540, 135, "strip", state) }
                runCatching { dumpTopRegion(decor, state) }
            }
            if (nowMs - lastRowDump > 5000L) {
                lastRowDump = nowMs
                runCatching { dumpRows(decor, state, activity.javaClass.simpleName) }
            }
            val sig = activity.javaClass.simpleName + "|clear=" + counts.cleared + "|cards=" + counts.cards + "|bars=" + counts.bars
            if (sig != lastLogSig) {
                lastLogSig = sig
                Log.i(TAG, "applied $sig")
            }
        } finally {
            applying = false
        }
    }

    // ── 壁纸解码 ─────────────────────────────────────────────────────────────

    private fun resolveBitmap(): Bitmap? {
        val night = isNight()
        val theme = HchatThemeStore.current(appContext, night)
        val packId = theme.packId ?: return null
        val relative = theme.asset("chatBackground") ?: return null
        val file = HchatThemeAssets.resolve(appContext, packId, relative) ?: return null
        val key = packId + ":" + relative
        val cached = cachedBitmap
        if (cached != null && !cached.isRecycled && cachedPath == file.absolutePath &&
            cachedModified == file.lastModified() && cachedThemeKey == key
        ) {
            return cached
        }
        val bitmap = decodeLimited(file) ?: return null
        cachedBitmap = bitmap
        cachedPath = file.absolutePath
        cachedModified = file.lastModified()
        cachedThemeKey = key
        missingLogged = false
        return bitmap
    }

    private fun decodeLimited(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val maxW = appContext.resources.displayMetrics.widthPixels.coerceAtLeast(1080)
        val maxH = appContext.resources.displayMetrics.heightPixels.coerceAtLeast(1920)
        var sample = 1
        while (bounds.outWidth / sample > maxW || bounds.outHeight / sample > maxH) sample *= 2
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    // ── 全局布局监听（切 tab / fragment 切换时自愈） ─────────────────────────

    private fun attachListener(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (listenerDecor?.get() === decor && layoutListener != null) return
        removeListener()
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (!active) return@OnGlobalLayoutListener
            val act = currentActivity?.get() ?: return@OnGlobalLayoutListener
            if (act !== activity) return@OnGlobalLayoutListener
            val now = System.currentTimeMillis()
            if (now - lastLayoutApply < 450L) return@OnGlobalLayoutListener
            lastLayoutApply = now
            mainHandler.postDelayed({
                if (!active || currentActivity?.get() !== activity) return@postDelayed
                if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                runCatching { applyNow(activity) }.onFailure { Log.i(TAG, "reapply failed: ${it.message}") }
            }, 90L)
        }
        runCatching { decor.viewTreeObserver.addOnGlobalLayoutListener(listener) }
        val scroll = ViewTreeObserver.OnScrollChangedListener {
            if (!active) return@OnScrollChangedListener
            val act = currentActivity?.get() ?: return@OnScrollChangedListener
            if (act !== activity) return@OnScrollChangedListener
            val now = System.currentTimeMillis()
            if (now - lastScrollApply < 160L) return@OnScrollChangedListener
            lastScrollApply = now
            mainHandler.postDelayed({
                if (!active || currentActivity?.get() !== activity) return@postDelayed
                if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                runCatching { applyNow(activity) }.onFailure { Log.i(TAG, "scroll reapply failed: ${it.message}") }
            }, 70L)
        }
        runCatching { decor.viewTreeObserver.addOnScrollChangedListener(scroll) }
        layoutListener = listener
        scrollListener = scroll
        listenerDecor = WeakReference(decor)
    }

    private fun removeListener() {
        val l = layoutListener
        val sc = scrollListener
        val d = listenerDecor?.get()
        if (d != null && d.viewTreeObserver.isAlive) {
            runCatching { if (l != null) d.viewTreeObserver.removeOnGlobalLayoutListener(l) }
            runCatching { if (sc != null) d.viewTreeObserver.removeOnScrollChangedListener(sc) }
        }
        layoutListener = null
        scrollListener = null
        listenerDecor = null
    }

    /** 8.0.80 的会话页是 LauncherUI 里的 Fragment（不是独立 Activity），按视图树里的会话控件判断。 */
    private fun hasChatView(v: View, depth: Int): Boolean {
        if (depth > 22 || !v.isShown) return false
        val n = v.javaClass.name
        if (n.contains("ChattingImageBG") || n.contains("ChattingUILayout") ||
            n.contains("MMChattingListView") || n.contains("ChattingScrollLayout")
        ) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (hasChatView(v.getChildAt(i) ?: continue, depth + 1)) return true
            }
        }
        return false
    }

    // ── 聊天页：清结构容器底板，露出窗口壁纸 ─────────────────────────────────

    private fun processChat(v: View, depth: Int, state: State) {
        if (depth > 26 || state.budget <= 0) return
        state.budget--
        if (!v.isShown) return
        val name = v.javaClass.name
        val counts = state.counts

        if (name.contains("ChattingImageBG")) {
            if (v is ImageView && v.drawable != null) {
                v.setImageDrawable(null)
                counts.cleared++
            }
            if (v.background != null && v.background !is BackdropDrawable) {
                v.background = null
                counts.cleared++
            }
            return
        }

        if (isOpaqueSolid(v)) {
            val structural = name.contains("ChattingUI") || name.contains("ChattingContent") ||
                name.contains("MMChattingListView") || name.contains("ChattingScrollLayout") ||
                name.contains("NestedScrollView") || name.contains("RecyclerView") ||
                name.contains("ListView") || name.contains("ActionBar") ||
                name.contains("MMWeUIBounceView") || name.contains("LayoutListenerView") ||
                name.contains("StatusBar")
            val fullPage = v.width >= state.sw * 0.9f && v.height >= state.sh * 0.5f
            var chrome = false
            if (v.width >= state.sw * 0.85f && v.height <= state.dp(90f)) {
                val cl = IntArray(2)
                v.getLocationOnScreen(cl)
                chrome = (cl[1] >= 0 && cl[1] <= state.dp(115f)) || cl[1] >= state.sh - state.dp(140f)
            }
            if (structural || fullPage || chrome) {
                v.background = null
                counts.cleared++
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i) ?: continue
                processChat(child, depth + 1, state)
                if (state.budget <= 0) break
            }
        }
    }

    // ── 其它页面：清底板 + 列表卡片 + 顶/底栏玻璃 ─────────────────────────────

    private fun processPages(v: View, depth: Int, state: State) {
        if (depth > 24 || state.budget <= 0) return
        state.budget--
        if (!v.isShown) return
        val name = v.javaClass.name
        if (name.contains("Chatting")) return
        // 下拉任务栏的把手（TaskBarBottomView）：微信在它里面自绘一条 #EDEDED 白条，这里直接透明隐藏。
        // AppBrandDesktopContainerView 是同一套浮层容器，一并隐藏，避免被误当成列表行。
        if (name.contains("TaskBarBottomView") || name.contains("AppBrandDesktopContainerView")) {
            if (v.alpha != 0f) v.alpha = 0f
            return
        }
        // 分隔细线 / 分组标题条（全宽、高 ≤ 12dp）：所有页面、任意位置一律清透明
        if (v.width >= state.sw * 0.8f && v.height in 1..state.dp(12f)) {
            val lb = v.background
            if (lb != null && lb !is BackdropDrawable && lb !is BackdropSliceDrawable && lb !is GlassCardDrawable) {
                v.background = null
                state.counts.cleared++
            }
        }
        val bg = v.background
        if (bg is GlassCardDrawable) {
            // 状态栏区域（y≈0 的整屏宽细条）之前被误套了玻璃卡片 → 改回透明
            val sl = IntArray(2)
            v.getLocationOnScreen(sl)
            if (sl[1] <= state.dp(12f) && v.width >= state.sw * 0.95f && v.height <= state.dp(70f)) {
                v.background = null
                state.counts.cleared++
                return
            }
            // 已处理过的卡片行直接跳过；底栏每次都要复查内部底板（微信切 tab 可能重置）
            if (isBottomBar(v, name, state)) clearOpaqueDescendants(v, 0, state)
            return
        }
        val counts = state.counts

        val isList = isListClass(name, v)
        val isScrollOrContainer = name.contains("LayoutListenerView") || name.contains("MMWeUIBounceView") ||
            name.contains("NestedScrollView") || name.contains("ScrollView") ||
            name.contains("RecyclerView") || name.contains("ViewPager") ||
            name.endsWith("ListView") || name.contains("PullDownListView")
        val bottomBar = isBottomBar(v, name, state)

        // 顶部细条（分隔线/装饰条）：不看背景类型，凡是顶部全宽细条一律清掉
        val curBg = v.background
        if (curBg != null && curBg !is BackdropDrawable && curBg !is BackdropSliceDrawable &&
            curBg !is GlassCardDrawable && v.width >= state.sw * 0.8f && v.height in 1..state.dp(16f)
        ) {
            val tl = IntArray(2)
            v.getLocationOnScreen(tl)
            if (tl[1] >= 0 && tl[1] <= state.dp(120f)) {
                v.background = null
                counts.cleared++
            }
        }

        if (isOpaqueSolid(v) && !bottomBar && v.width >= state.sw * 0.9f) {
            // 最底部的导航条/底栏底座（全宽、贴着屏幕下沿）直接清透明，露出窗口壁纸
            val bl = IntArray(2)
            v.getLocationOnScreen(bl)
            if (bl[1] > 0 && bl[1] >= state.sh - state.dp(135f) && v.height <= state.dp(170f)) {
                v.background = null
                counts.cleared++
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) processPages(v.getChildAt(i) ?: continue, depth + 1, state)
                }
                return
            }
        }
        if (isOpaqueSolid(v)) {
            when {
                bottomBar -> {
                    if (bg !is GlassCardDrawable || bg.styleKey != state.barKey) {
                        v.background = GlassCardDrawable(state.barColor, state.cornerPx)
                        counts.bars++
                    }
                    clearOpaqueDescendants(v, 0, state)
                    return
                }
                isTopThin(v, state) -> {
                    v.background = null
                    counts.cleared++
                }
                isTopBarStrip(v, state) -> {
                    // 顶部横条（ActionBarContainer / Toolbar 等的 #EDEDED 底）：清透明露壁纸
                    v.background = null
                    counts.cleared++
                }
                isScrollOrContainer || isList -> {
                    v.background = null
                    counts.cleared++
                }
                v.width >= state.sw * 0.85f && v.height >= state.sh * 0.5f -> {
                    v.background = null
                    counts.cleared++
                }
                isLooseRow(v, state) -> {
                    if (isBlankRow(v)) {
                        v.background = null
                        counts.cleared++
                    } else {
                        styleRow(v, state)
                    }
                }
            }
        }

        if (isList && v is ViewGroup) {
            styleListRows(v, state)
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i) ?: continue
                processPages(child, depth + 1, state)
                if (state.budget <= 0) break
            }
        }
    }

    /** 顶/底栏：铺该 View 所处屏幕位置对应的壁纸切片（不透明、与窗口壁纸无缝，列表滚到底下不透字）。 */
    private fun applyWallpaperSlice(v: View, state: State, counts: Counts) {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val key = "slice:" + loc[1] + ":" + v.height
        val cur = v.background
        if (cur is BackdropSliceDrawable && cur.styleKey == key) return
        if (v.height <= 0 || v.width <= 0) return
        v.background = BackdropSliceDrawable(state.bitmap, loc[1], state.sw, state.sh, key)
        counts.bars++
    }

    /** 顶部细白条（状态栏/标题栏里的装饰条、分隔条）：清透明露出父级壁纸切片。 */
    private fun isTopThin(v: View, state: State): Boolean {
        if (v.width < state.sw * 0.85f || v.height > state.dp(30f)) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return loc[1] >= 0 && loc[1] <= state.dp(125f)
    }

    /** 顶部整条标题栏底（ActionBarContainer / 我页白底 ImageView 等）：清透明露壁纸。 */
    private fun isTopBarStrip(v: View, state: State): Boolean {
        if (v.width < state.sw * 0.85f || v.height > state.dp(260f)) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return loc[1] >= 0 && loc[1] <= state.dp(130f)
    }

    /** 不在列表里、但长得像整行条目的不透明底板（会话 header、设置页白行、我页资料块）。 */
    private fun isLooseRow(v: View, state: State): Boolean {
        if (v.width < state.sw * 0.75f) return false
        if (v.height < state.dp(24f) || v.height > state.dp(420f)) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return loc[1] > state.dp(30f)
    }

    /** 空占位行（没有任何可见文字/图片内容）：不套卡片，直接清透明。 */
    private fun isBlankRow(v: View): Boolean = !hasVisibleContent(v)

    private fun hasVisibleContent(v: View): Boolean {
        if (v is TextView) {
            val t = v.text
            if (!t.isNullOrBlank()) return true
            if (v.compoundDrawables.any { it != null }) return true
        }
        if (v is ImageView && v.drawable != null) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (!c.isShown) continue
                if (hasVisibleContent(c)) return true
            }
        }
        return false
    }

    private fun isListClass(name: String, v: View): Boolean {
        if (name.contains("Chatting") || name.contains("MMChatting")) return false
        return name.contains("RecyclerView") || name.endsWith("ListView") ||
            name.contains("PullDownListView") || name.contains("AbsListView")
    }

    private fun isBottomBar(v: View, name: String, state: State): Boolean {
        if (name.contains("BottomTab") || name.contains("TaskBarBottomView") ||
            name.contains("LauncherUIBottomTab")
        ) return true
        if (v.width >= state.sw * 0.95f && v.height in state.dp(44f)..state.dp(110f)) {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            if (loc[1] > 0 && loc[1] + v.height >= state.sh - state.dp(10f)) return true
        }
        return false
    }

    private fun isTopBarLike(v: View, name: String, state: State): Boolean {
        if (v.width < state.sw * 0.9f) return false
        if (v.height < state.dp(36f) || v.height > state.dp(120f)) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return loc[1] <= state.dp(140f) &&
            (name.contains("ActionBar") || name.contains("StatusBar") || name.contains("TitleBar") ||
                name.contains("TopBar") || name.contains("Header") ||
                (v.height in state.dp(40f)..state.dp(96f)))
    }

    private fun styleListRows(list: ViewGroup, state: State) {
        val listW = list.width
        if (listW <= 0) return
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            if (!child.isShown) continue
            val cn = child.javaClass.name
            val overlay = cn.contains("TaskBar") || cn.contains("AppBrand") || cn.contains("Desktop")
            val huge = child.height > state.dp(130f)
            if (overlay || huge) {
                // 覆盖层/超大容器（TaskBarContainer、AppBrandDesktop…）不是会话行：之前误套的卡片还原
                if (child.background is GlassCardDrawable) {
                    child.background = null
                    val lp = child.layoutParams
                    if (lp is ViewGroup.MarginLayoutParams &&
                        lp.leftMargin == state.insetPx && lp.rightMargin == state.insetPx
                    ) {
                        lp.leftMargin = 0
                        lp.rightMargin = 0
                        lp.bottomMargin = 0
                        child.layoutParams = lp
                    }
                    state.counts.cleared++
                }
                continue
            }
            if (child.height <= state.dp(2f) && child.background != null) {
                child.background = null
                continue
            }
            if (child.height < state.minRowH) continue
            if (child.width < listW * 0.5f) continue
            if (isBlankRow(child)) {
                if (child.background is GlassCardDrawable) {
                    child.background = null
                    state.counts.cleared++
                }
                continue
            }
            styleRow(child, state)
        }
    }

    private fun styleRow(row: View, state: State) {
        val lp = row.layoutParams
        if (lp is ViewGroup.MarginLayoutParams) {
            if (lp.leftMargin != state.insetPx || lp.rightMargin != state.insetPx || lp.bottomMargin != state.gapPx) {
                lp.leftMargin = state.insetPx
                lp.rightMargin = state.insetPx
                lp.bottomMargin = state.gapPx
                row.layoutParams = lp
            }
        }
        val cur = row.background
        if (cur !is GlassCardDrawable || cur.styleKey != state.cardKey) {
            row.background = GlassCardDrawable(state.cardColor, state.cornerPx)
            state.counts.cards++
        }
        if (row.width > 0 && row.height > 0) stripRowFills(row, 0, state)
    }

    /** 行内盖住整行的不透明底板（白底/九宫格/状态列表/过渡层）清掉，让卡片露出来。 */
    private fun stripRowFills(v: View, depth: Int, state: State) {
        if (depth > 6 || v !is ViewGroup) return
        val pw = v.width
        val ph = v.height
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i) ?: continue
            if (!c.isShown) continue
            val d = c.background
            if (d != null && d !is GlassCardDrawable && d !is BackdropDrawable && d !is BackdropSliceDrawable) {
                val wide = pw > 0 && c.width * 10 >= pw * 5
                val tall = ph > 0 && c.height * 100 >= ph * 30
                if (wide && tall) {
                    c.background = null
                    state.counts.cleared++
                }
            }
            stripRowFills(c, depth + 1, state)
        }
    }

    /** 清掉底栏内部盖住整条栏的不透明底板（如内层 LinearLayout #f7f7f7），保留小图标/角标。 */
    private fun clearOpaqueDescendants(v: View, depth: Int, state: State) {
        if (depth > 8 || v !is ViewGroup) return
        val pw = v.width
        val ph = v.height
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i) ?: continue
            if (!c.isShown) continue
            if (isOpaqueSolid(c)) {
                val big = (pw <= 0 || c.width * 10 >= pw * 6) && (ph <= 0 || c.height * 10 >= ph * 4)
                if (big) {
                    c.background = null
                    state.counts.cleared++
                }
            }
            clearOpaqueDescendants(c, depth + 1, state)
        }
    }

    private fun isOpaqueSolid(v: View): Boolean {
        val d = v.background ?: return false
        if (d is BackdropDrawable || d is BackdropSliceDrawable || d is GlassCardDrawable) return false
        if (d is ColorDrawable) return android.graphics.Color.alpha(d.color) > 200
        if (d is GradientDrawable) {
            val c = d.color?.defaultColor ?: return false
            return android.graphics.Color.alpha(c) > 200
        }
        val n = d.javaClass.name
        // 其余类型（NinePatch / StateList / Inset / Ripple / 自定义 Shape 等）一律按不透明底处理，
        // 由调用方按尺寸/位置决定要不要清；设置页白行就是 Ripple 类背景之前漏掉了。
        if (n.contains("NinePatchDrawable") || n.contains("StateListDrawable") || n.contains("InsetDrawable")) {
            return v.width >= (40 * density).toInt() && v.height >= (20 * density).toInt()
        }
        return v.width >= (40 * density).toInt() && v.height >= (20 * density).toInt()
    }

    // ── Drawable ──────────────────────────────────────────────────────────────

    /** 窗口壁纸：center-crop 铺满整个窗口（含状态栏/导航栏区域）。 */
    private class BackdropDrawable(private val bitmap: Bitmap) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val src = android.graphics.Rect()
        private val dst = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val iw = bitmap.width
            val ih = bitmap.height
            if (iw <= 0 || ih <= 0) return
            val scale = maxOf(b.width() / iw.toFloat(), b.height() / ih.toFloat())
            val sw = (b.width() / scale).toInt().coerceAtLeast(1).coerceAtMost(iw)
            val sh = (b.height() / scale).toInt().coerceAtLeast(1).coerceAtMost(ih)
            val left = ((iw - sw) / 2).coerceAtLeast(0)
            val top = ((ih - sh) / 2).coerceAtLeast(0)
            src.set(left, top, left + sw, top + sh)
            dst.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            canvas.drawBitmap(bitmap, src, dst, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.setColorFilter(colorFilter)
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    /** 壁纸切片：按 View 在屏幕上的 Y 位置取壁纸对应条带，和窗口壁纸逐像素对齐。 */
    private class BackdropSliceDrawable(
        private val bitmap: Bitmap,
        private val topOnScreen: Int,
        private val screenW: Int,
        private val screenH: Int,
        val styleKey: String
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val src = android.graphics.Rect()
        private val dst = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val iw = bitmap.width
            val ih = bitmap.height
            if (iw <= 0 || ih <= 0 || screenW <= 0 || screenH <= 0) return
            val scale = maxOf(screenW / iw.toFloat(), screenH / ih.toFloat())
            val cropW = screenW / scale
            val cropH = screenH / scale
            val originX = (iw - cropW) / 2f
            val originY = (ih - cropH) / 2f
            val left = originX + b.left / scale
            val top = originY + (topOnScreen + b.top) / scale
            val right = originX + b.right / scale
            val bottom = originY + (topOnScreen + b.bottom) / scale
            src.set(
                left.toInt().coerceIn(0, iw - 1),
                top.toInt().coerceIn(0, ih - 1),
                right.toInt().coerceIn(1, iw),
                bottom.toInt().coerceIn(1, ih)
            )
            if (src.width() <= 0 || src.height() <= 0) return
            dst.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            canvas.drawBitmap(bitmap, src, dst, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.setColorFilter(colorFilter)
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    /** 磨砂玻璃卡片：半透明底 + 1.2dp 白色柔和描边。 */
    private class GlassCardDrawable(private val tintColor: Int, private val corner: Float) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = tintColor
        }
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * density
            this.color = 0x40FFFFFF
        }
        private val rect = RectF()
        val styleKey: String = "card:" + Integer.toHexString(tintColor) + ":" + corner.toInt()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            rect.set(b)
            val r = minOf(corner, minOf(rect.width(), rect.height()) / 2f).coerceAtLeast(0f)
            canvas.drawRoundRect(rect, r, r, fill)
            if (r > 0f && rim.strokeWidth > 0f) {
                val half = rim.strokeWidth / 2f
                rect.inset(half, half)
                if (rect.width() > 0f && rect.height() > 0f) {
                    canvas.drawRoundRect(rect, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), rim)
                }
            }
        }

        override fun setAlpha(alpha: Int) {
            fill.alpha = alpha
            rim.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fill.setColorFilter(colorFilter)
            rim.setColorFilter(colorFilter)
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        companion object {
            private val density: Float = android.content.res.Resources.getSystem().displayMetrics.density
        }
    }

    private var dumpDiag = true
    private var lastHitDump = 0L
    private var lastRowDump = 0L
    private var lastRowSig = ""

    /** 诊断：列出当前屏幕上所有全宽候选行的类名/尺寸/位置/背景类（任意页面，5 秒一次，内容变了才打）。 */
    private fun dumpRows(root: View, state: State, act: String) {
        val out = ArrayList<String>()
        val gr = android.graphics.Rect()
        fun walk(v: View, d: Int) {
            if (d > 26 || out.size >= 60) return
            if (!v.isShown) return
            val w = v.width
            val h = v.height
            if (w >= state.sw * 0.5f && h in 1..state.dp(200f) && w <= state.sw + 10 && v.getGlobalVisibleRect(gr)) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                val bg = v.background
                val bg0 = bg?.javaClass?.simpleName?.take(16) ?: "null"
                val extra = if (bg is ColorDrawable) "(#${Integer.toHexString(bg.color)})" else ""
                val blank = if (isBlankRow(v)) "!blank" else ""
                val txt = (v as? TextView)?.text?.toString()?.take(8)?.replace("\n", " ")
                out += v.javaClass.name.substringAfterLast('.') + "/" + w + "x" + h + "@" + loc[1] + "," + loc[0] +
                    "/" + bg0 + extra + blank + (if (txt.isNullOrEmpty()) "" else "=「$txt」")
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, d + 1)
            }
        }
        walk(root, 0)
        val s = act + ": " + out.joinToString(" ")
        if (s != lastRowSig) {
            lastRowSig = s
            Log.i(TAG, "rows: " + s.take(3600))
        }
    }

    private fun dumpHits(root: View, px: Int, py: Int, label: String, state: State) {
        val out = ArrayList<String>()
        fun walk(v: View, d: Int, parentName: String) {
            if (d > 28 || !v.isShown) return
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            if (px in loc[0]..(loc[0] + v.width) && py in loc[1]..(loc[1] + v.height)) {
                val bg = v.background
                val fg = v.foreground
                if ((bg != null || v.height <= 320) && v.height <= 900 && v.width <= state.sw + 10) {
                    out += v.javaClass.name.substringAfterLast('.') + "[" + v.width + "x" + v.height + "@" + loc[1] + " " +
                        (bg?.javaClass?.simpleName ?: "nobg") +
                        (if (bg is ColorDrawable) "(#${Integer.toHexString(bg.color)})" else "") +
                        (if (fg != null) " fg=" + fg.javaClass.simpleName else "") +
                        " p=" + parentName + "]"
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, d + 1, v.javaClass.simpleName)
            }
        }
        walk(root, 0, "-")
        Log.i(TAG, "hits@$label: " + out.takeLast(10).reversed().joinToString(" | "))
    }

    /** 诊断：列出顶部区域（y 0..160dp 内、宽 ≥ 半屏）的所有可见 View，含背景/前景/可见性/透明度。 */
    private fun dumpTopRegion(root: View, state: State) {
        val out = ArrayList<String>()
        fun walk(v: View, d: Int) {
            if (d > 26 || out.size > 44) return
            if (!v.isShown) return
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val bottom = loc[1] + v.height
            if (loc[1] <= state.dp(160f) && bottom >= state.dp(40f) &&
                v.width >= state.sw * 0.5f && v.width <= state.sw + 10
            ) {
                val bg = v.background
                val fg = v.foreground
                val extra = if (bg is ColorDrawable) "(#${Integer.toHexString(bg.color)})" else ""
                out += v.javaClass.name.substringAfterLast('.') + "[" + v.width + "x" + v.height +
                    "@" + loc[1] + " w=" + loc[0] + " " + (bg?.javaClass?.simpleName ?: "nobg") + extra +
                    (if (fg != null) " fg=" + fg.javaClass.simpleName else "") +
                    " vis=" + v.visibility + " a=" + v.alpha + "]"
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, d + 1)
            }
        }
        walk(root, 0)
        Log.i(TAG, "topRegion: " + out.joinToString(" | "))
    }

    /** 临时诊断：列出顶/底区域所有全宽 View 的类名、背景与位置。 */
    private fun dumpBars(decor: View, state: State) {
        val sb = StringBuilder()
        dumpBarsRec(decor, state, sb, 0)
        Log.i(TAG, "dumpBars: " + sb.toString())
    }

    private fun dumpBarsRec(v: View, state: State, sb: StringBuilder, depth: Int) {
        if (depth > 22 || sb.length > 3500) return
        if (!v.isShown) return
        val w = v.width
        val h = v.height
        if (w >= state.sw * 0.85f && h > 0 && h <= state.dp(140f)) {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val top = loc[1] <= state.dp(150f)
            val bottom = loc[1] + h >= state.sh - state.dp(150f)
            if (top || bottom) {
                val bg = v.background
                sb.append(if (top) "T:" else "B:").append(v.javaClass.name.substringAfterLast('.'))
                    .append('/').append(h).append('/').append(loc[1])
                    .append('/').append(bg?.javaClass?.simpleName ?: "null")
                    .append(if (bg is ColorDrawable) "(#${Integer.toHexString(bg.color)})" else "")
                    .append(' ')
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) dumpBarsRec(v.getChildAt(i) ?: continue, state, sb, depth + 1)
        }
    }

    private companion object {
        const val TAG = "Hchat:Backdrop"
    }
}
