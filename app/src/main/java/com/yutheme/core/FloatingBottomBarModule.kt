package com.yutheme.core

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference

/**
 * F2 · 独立悬浮胶囊底栏模块（对标 Weave Lar; 架构 + 需求确认单 Q1=A）。
 *
 * 核心设计原则：
 *  1. 绝不改微信原生 LauncherUIBottomTabView 的 translationY 或 LayoutParams，零全局 setTranslationY Hook。
 *  2. 原底栏仅设置 alpha = 0f 与 IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS(4)，保留微信全套原逻辑。
 *  3. 在原底栏父容器（同级 indexOfChild + 1，或最近 FrameLayout/RelativeLayout 容器）挂载独立悬浮胶囊，
 *     天然处于首页层级、在 ChattingUIFragment 之下，进聊天自动被盖住、退回首页自动露出。
 *  4. Q1=A：直接复用微信原生 4 个 Tab 的图标（MirrorIconView 实时绘制原 TabIconView）、文字、未读数角标与红点，
 *     点击事件通过 performClick() 原样转发回微信原生 Tab。
 *  5. 当原底栏被微信隐藏（如下拉小程序面板 visibility != VISIBLE 或下移出屏）时同步隐藏胶囊。
 *  6. 异常降级：任意环节找不到合法 4 Tab 或挂载失败时，自动撤回并恢复原底栏可见。
 */
object FloatingBottomBarModule {
    private const val TAG = "YuTheme"
    private const val TAB_COUNT = 4

    private val mainHandler = Handler(Looper.getMainLooper())

    private class OrigTabRefs(
        val clickTarget: View,
        val iconView: View,
        val badgeText: TextView?,
        val redDot: ImageView?,
        val titleText: TextView?
    )

    private class Binding(
        val activityRef: WeakReference<Activity>,
        val origBarRef: WeakReference<View>,
        val floatingBar: FloatingCapsuleBarView,
        val layoutListener: View.OnLayoutChangeListener
    )

    fun install(classLoader: ClassLoader) {
        hookBottomTabView(classLoader)
        hookTabIconView(classLoader)
        Log.i(TAG, "FloatingBottomBarModule hooks installed")
    }

    /** 在 LauncherUI 上挂载或更新独立悬浮胶囊底栏。 */
    fun apply(activity: Activity, session: ThemeSession) {
        if (!PageScope.isLauncher(activity)) return
        val decor = activity.window?.decorView ?: return
        val origBar = PageScope.findFirstByClassName(decor, "LauncherUIBottomTabView", maxDepth = 20)
            ?: return

        val existing = origBar.getTag(Tags.FLOATING_BAR_BINDING) as? Binding
        if (existing != null && existing.floatingBar.parent != null) {
            existing.floatingBar.updateSession(session)
            enforceOrigHidden(activity, origBar)
            existing.floatingBar.syncFromOrigin()
            return
        }

        // 先尝试解析微信原生 4 个 Tab；结构不符直接降级回原生底栏
        val tabs = extractOrigTabs(origBar)
        if (tabs == null) {
            Log.w(TAG, "LauncherUIBottomTabView structure mismatch, fallback to native bottom bar")
            restoreSingle(origBar)
            return
        }

        val mountTarget = findMountHost(origBar)
        if (mountTarget == null) {
            Log.w(TAG, "No suitable FrameLayout/RelativeLayout parent for floating bar, fallback")
            restoreSingle(origBar)
            return
        }

        val (host, insertIndex) = mountTarget
        runCatching {
            val capsule = FloatingCapsuleBarView(activity, session, origBar, tabs)
            capsule.setTag(Tags.FLOATING_BAR, true)
            val lp = buildLayoutParams(host, decor, session.density)
            if (insertIndex in 0..host.childCount) {
                host.addView(capsule, insertIndex, lp)
            } else {
                host.addView(capsule, lp)
            }

            enforceOrigHidden(activity, origBar)

            val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (!ThemeEngine.isActive()) return@OnLayoutChangeListener
                capsule.syncFromOrigin()
            }
            origBar.addOnLayoutChangeListener(layoutListener)
            origBar.setTag(
                Tags.FLOATING_BAR_BINDING,
                Binding(WeakReference(activity), WeakReference(origBar), capsule, layoutListener)
            )
            capsule.syncFromOrigin()
        }.onFailure { err ->
            Log.w(TAG, "Mount floating bottom bar failed, fallback to native: ${err.message}")
            restoreSingle(origBar)
        }
    }

    /** 关闭主题时拆除悬浮胶囊底栏并恢复微信原底栏。 */
    fun restore(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        val origBar = PageScope.findFirstByClassName(decor, "LauncherUIBottomTabView", maxDepth = 20)
        if (origBar != null) {
            restoreSingle(origBar)
        }
        // 兜底清除任意残留的悬浮栏 View
        if (decor is ViewGroup) {
            removeFloatingViews(decor)
        }
    }

    private fun restoreSingle(origBar: View) {
        val binding = origBar.getTag(Tags.FLOATING_BAR_BINDING) as? Binding
        origBar.setTag(Tags.FLOATING_BAR_BINDING, null)
        if (binding != null) {
            runCatching { origBar.removeOnLayoutChangeListener(binding.layoutListener) }
            val parent = binding.floatingBar.parent as? ViewGroup
            runCatching { parent?.removeView(binding.floatingBar) }
        }
        ViewStateBackup.restoreView(origBar)
    }

    private fun removeFloatingViews(group: ViewGroup) {
        var i = group.childCount - 1
        while (i >= 0) {
            val child = group.getChildAt(i)
            if (child.getTag(Tags.FLOATING_BAR) == true) {
                runCatching { group.removeViewAt(i) }
            } else if (child is ViewGroup) {
                removeFloatingViews(child)
            }
            i--
        }
    }

    /** PreDraw / 聊天退出后快速同步胶囊状态。 */
    fun syncQuick(decor: ViewGroup) {
        val origBar = PageScope.findFirstByClassName(decor, "LauncherUIBottomTabView", maxDepth = 18)
            ?: return
        val binding = origBar.getTag(Tags.FLOATING_BAR_BINDING) as? Binding ?: return
        if (origBar.alpha != 0f) origBar.alpha = 0f
        binding.floatingBar.syncFromOrigin()
    }

    /**
     * PreDraw 快路径 O(1) 同步：在每帧绘制前直接对齐原底栏可见性与平移动画，
     * 解决 LauncherUIBottomTabView 未重写 View.setVisibility/setTranslationY 导致下拉小程序面板时
     * 悬浮胶囊未同步隐藏的问题，同时保持 0 全局 View Hook。
     */
    fun syncVisibilityFast(origBar: View) {
        val binding = origBar.getTag(Tags.FLOATING_BAR_BINDING) as? Binding ?: return
        binding.floatingBar.syncVisibilityAndTranslationOnly()
    }

    private fun enforceOrigHidden(activity: Activity, origBar: View) {
        if (origBar.alpha != 0f) {
            ViewStateBackup.captureAlpha(origBar, activity)
            origBar.alpha = 0f
        }
        if (origBar.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
            ViewStateBackup.captureAccessibility(origBar, activity)
            origBar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        GuardRegistry.register(activity.window?.decorView as? ViewGroup, origBar, GuardRegistry.KIND_HIDDEN)
    }

    /**
     * 查找最适合挂载独立悬浮胶囊的父容器：
     * 优先选择 origBar 的直接父容器（若为 FrameLayout/RelativeLayout），插在 indexOfChild + 1；
     * 否则向上找到首页层级内最近的 FrameLayout/RelativeLayout。
     */
    private fun findMountHost(origBar: View): Pair<ViewGroup, Int>? {
        val direct = origBar.parent as? ViewGroup ?: return null
        if (direct is FrameLayout || direct is RelativeLayout) {
            val idx = direct.indexOfChild(origBar)
            return direct to (if (idx >= 0) idx + 1 else direct.childCount)
        }
        var cur: View? = direct
        var child: View = origBar
        repeat(4) {
            val p = cur?.parent as? ViewGroup ?: return null
            if (p is FrameLayout || p is RelativeLayout) {
                val idx = p.indexOfChild(child)
                return p to (if (idx >= 0) idx + 1 else p.childCount)
            }
            child = cur!!
            cur = p
        }
        return null
    }

    private fun buildLayoutParams(host: ViewGroup, decor: View, density: Float): ViewGroup.MarginLayoutParams {
        val heightPx = (58f * density).toInt()
        val sideMarginPx = (20f * density).toInt()
        val navBottomPx = resolveNavBarInsetBottom(decor)
        val bottomMarginPx = navBottomPx + (12f * density).toInt()

        return when (host) {
            is FrameLayout -> FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                leftMargin = sideMarginPx
                rightMargin = sideMarginPx
                bottomMargin = bottomMarginPx
            }
            is RelativeLayout -> RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                addRule(RelativeLayout.CENTER_HORIZONTAL)
                leftMargin = sideMarginPx
                rightMargin = sideMarginPx
                bottomMargin = bottomMarginPx
            }
            else -> ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            ).apply {
                leftMargin = sideMarginPx
                rightMargin = sideMarginPx
                bottomMargin = bottomMarginPx
            }
        }
    }

    /** 仅读取系统导航栏/手势条高度（不混入输入法高度）。 */
    private fun resolveNavBarInsetBottom(decor: View): Int {
        val insets = decor.rootWindowInsets ?: return 0
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        } else {
            @Suppress("DEPRECATION")
            insets.stableInsetBottom
        }
    }

    /**
     * 解析微信原生 LauncherUIBottomTabView 的 4 个 Tab 节点：
     * LauncherUIBottomTabView -> LinearLayout(n=4) -> 4 * RelativeLayout ->
     *   LinearLayout(n=2) -> [RelativeLayout(TabIconView, badge TextView, redDot ImageView), title TextView]
     */
    private fun extractOrigTabs(origBar: View): List<OrigTabRefs>? {
        val rootGroup = origBar as? ViewGroup ?: return null
        val rowGroup = findTabRow(rootGroup) ?: return null
        if (rowGroup.childCount < TAB_COUNT) return null

        val result = ArrayList<OrigTabRefs>(TAB_COUNT)
        for (i in 0 until TAB_COUNT) {
            val tabRoot = rowGroup.getChildAt(i) ?: return null
            val icon = findDescendantBySuffix(tabRoot, "TabIconView") ?: return null
            val allTexts = ArrayList<TextView>(3)
            collectTextViews(tabRoot, allTexts)
            // 图标容器里的 TextView 是数字角标，图标容器外的是 Tab 标题
            val iconParent = icon.parent as? ViewGroup
            var badge: TextView? = null
            var title: TextView? = null
            for (tv in allTexts) {
                if (iconParent != null && tv.parent === iconParent) {
                    badge = tv
                } else if (title == null) {
                    title = tv
                }
            }
            var redDot: ImageView? = null
            if (iconParent != null) {
                for (j in 0 until iconParent.childCount) {
                    val c = iconParent.getChildAt(j)
                    if (c is ImageView && c !== icon) {
                        redDot = c
                        break
                    }
                }
            }
            result.add(OrigTabRefs(tabRoot, icon, badge, redDot, title))
        }
        return result
    }

    private fun findTabRow(root: ViewGroup): ViewGroup? {
        if (root is LinearLayout && root.childCount >= TAB_COUNT) return root
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i)
            if (c is LinearLayout && c.childCount >= TAB_COUNT) return c
            if (c is ViewGroup) {
                findTabRow(c)?.let { return it }
            }
        }
        return null
    }

    private fun findDescendantBySuffix(v: View, suffix: String): View? {
        val n = v.javaClass.name
        if (n == suffix || n.endsWith(".$suffix")) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findDescendantBySuffix(v.getChildAt(i) ?: continue, suffix)?.let { return it }
            }
        }
        return null
    }

    private fun collectTextViews(v: View, out: MutableList<TextView>) {
        if (v is TextView) {
            out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectTextViews(v.getChildAt(i) ?: continue, out)
            }
        }
    }

    // ── 定向精准 Hook（仅针对 LauncherUIBottomTabView 与 TabIconView）────────

    private fun hookBottomTabView(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClassIfExists(
            "com.tencent.mm.ui.LauncherUIBottomTabView", classLoader
        ) ?: return

        val syncHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!ThemeEngine.isActive()) return
                val bar = param.thisObject as? View ?: return
                scheduleSync(bar)
                if (param.method.name == "setTo") {
                    val act = ViewStateBackup.findActivity(bar.context)
                    if (act != null && PageScope.isLauncher(act)) {
                        ThemeEngine.scheduleRefresh(act, "tabSetTo", delayMs = 110L)
                    }
                }
            }
        }
        for (methodName in arrayOf(
            "setTo",
            "setVisibility",
            "setTranslationY",
            "updateMainTabUnread",
            "updateContactTabUnread",
            "updateFriendTabUnread",
            "showFriendTabPoint",
            "showSettingsTabPoint",
            "onLayout"
        )) {
            runCatching { XposedBridge.hookAllMethods(cls, methodName, syncHook) }
        }
    }

    private fun hookTabIconView(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClassIfExists(
            "com.tencent.mm.ui.TabIconView", classLoader
        ) ?: return
        runCatching {
            XposedBridge.hookAllMethods(cls, "setFocusAlpha", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val icon = param.thisObject as? View ?: return
                    val origBar = findParentBottomTabBar(icon) ?: return
                    val binding = origBar.getTag(Tags.FLOATING_BAR_BINDING) as? Binding ?: return
                    binding.floatingBar.invalidateIcons()
                }
            })
        }
    }

    private fun findParentBottomTabBar(v: View): View? {
        var cur = v.parent as? View
        repeat(6) {
            val c = cur ?: return null
            if (c.javaClass.name.endsWith(".LauncherUIBottomTabView")) return c
            cur = c.parent as? View
        }
        return null
    }

    private fun scheduleSync(origBar: View) {
        val binding = origBar.getTag(Tags.FLOATING_BAR_BINDING) as? Binding ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (ThemeEngine.isActive()) {
                binding.floatingBar.syncFromOrigin()
            }
        } else {
            mainHandler.post {
                if (!ThemeEngine.isActive()) return@post
                binding.floatingBar.syncFromOrigin()
            }
        }
    }

    // ── 独立悬浮胶囊视图与镜像槽位 ────────────────────────────────────────────

    private class MirrorIconView(
        context: Context,
        origIcon: View
    ) : View(context) {
        private val origRef = WeakReference(origIcon)
        /** 主题包提供底部 Tab 图标时优先由它绘制（返回 true 表示已画，不再镜像微信原生图标）。 */
        var assetDrawer: ((Canvas, Int, Int) -> Boolean)? = null

        init {
            setWillNotDraw(false)
            isClickable = false
            isFocusable = false
        }

        override fun onDraw(canvas: Canvas) {
            val drawer = assetDrawer
            if (drawer != null && drawer(canvas, width, height)) return
            val orig = origRef.get() ?: return
            val ow = orig.width
            val oh = orig.height
            if (ow <= 0 || oh <= 0 || width <= 0 || height <= 0) return
            val sx = width.toFloat() / ow.toFloat()
            val sy = height.toFloat() / oh.toFloat()
            val scale = minOf(sx, sy)
            val dx = (width - ow * scale) / 2f
            val dy = (height - oh * scale) / 2f
            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            orig.draw(canvas)
            canvas.restore()
        }
    }

    private class SlotViews(
        val orig: OrigTabRefs,
        val container: FrameLayout,
        val mirrorIcon: MirrorIconView,
        val titleView: TextView,
        val badgeView: TextView,
        val dotView: View,
        val index: Int
    )

    private class FloatingCapsuleBarView(
        context: Context,
        private var session: ThemeSession,
        origBar: View,
        origTabs: List<OrigTabRefs>
    ) : LinearLayout(context) {

        private val origBarRef = WeakReference(origBar)
        private val capsuleDrawable = FloatingCapsuleDrawable(session)
        private val slots = ArrayList<SlotViews>(TAB_COUNT)
        private val selectedFlags = BooleanArray(TAB_COUNT)
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val iconDst = RectF()

        // ── 切页液滴动效（TabLiquidEffect）状态 ──
        private var liquidEffect: TabLiquidEffect? = null
        private var effectStartAt = 0L
        private var firstSyncDone = false
        private var lastSelectedIndex = -1
        private val effectRunnable = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val eff = liquidEffect
                if (eff == null || eff.isDone(now)) {
                    liquidEffect = null
                    resetJelly()
                    invalidate()
                    return
                }
                applyJelly(now - effectStartAt)
                invalidate()
                postOnAnimation(this)
            }
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = capsuleDrawable
            elevation = 6f * session.density
            clipChildren = true
            clipToPadding = true
            val padH = (10f * session.density).toInt()
            setPadding(padH, 0, padH, 0)
            isClickable = true // 拦截空白处点击，避免穿透到下方列表

            val d = session.density
            for ((idx, tab) in origTabs.withIndex()) {
                val slot = buildSlot(context, tab, d, idx)
                slots.add(slot)
                addView(
                    slot.container,
                    LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                )
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            pivotX = w / 2f
            pivotY = h / 2f
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val eff = liquidEffect ?: return
            val now = SystemClock.uptimeMillis()
            if (eff.isDone(now)) {
                liquidEffect = null
                return
            }
            eff.draw(canvas, now)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(effectRunnable)
            liquidEffect = null
            resetJelly()
            super.onDetachedFromWindow()
        }

        private fun resetJelly() {
            if (scaleX != 1f) scaleX = 1f
            if (scaleY != 1f) scaleY = 1f
            if (rotation != 0f) rotation = 0f
        }

        /** 胶囊果冻回弹：前段下压、后段回弹过冲，整体带一点倾斜，阻尼正弦衰减。 */
        private fun applyJelly(elapsedMs: Long) {
            val t = (elapsedMs / 540f).coerceIn(0f, 1f)
            if (t >= 1f) {
                resetJelly()
                return
            }
            val damp = (1f - t) * (1f - t)
            val wobble = kotlin.math.sin(t * Math.PI.toFloat() * 2.4f) * damp
            scaleY = 1f - wobble * 0.075f
            scaleX = 1f + wobble * 0.032f
            rotation = -wobble * 1.15f
        }

        private fun iconCenter(index: Int): PointF? {
            val slot = slots.getOrNull(index) ?: return null
            val icon = slot.mirrorIcon
            if (icon.width <= 0 || icon.height <= 0 || width <= 0 || height <= 0) return null
            val ic = IntArray(2)
            val bc = IntArray(2)
            icon.getLocationInWindow(ic)
            getLocationInWindow(bc)
            return PointF(
                (ic[0] - bc[0]) + icon.width / 2f,
                (ic[1] - bc[1]) + icon.height / 2f
            )
        }

        /** 选中态从 from 切到 to：起一颗主题色水滴从旧 Tab 飞向新 Tab，并带动胶囊果冻回弹。 */
        private fun startTabSwitch(from: Int, to: Int) {
            if (!session.tabSwitchEffect) return
            if (from == to || from !in slots.indices || to !in slots.indices) return
            val a = iconCenter(from) ?: return
            val b = iconCenter(to) ?: return
            val d = session.density
            // 峰值抬升：留出弧线空间但不飞出胶囊顶部被裁掉
            // 水滴中段半径约 8dp，顶部留 2dp 余量，避免飞出胶囊被裁	
            val lift = kotlin.math.min(13f * d, kotlin.math.max(4f * d, a.y - 10.5f * d))
            val started = SystemClock.uptimeMillis()
            effectStartAt = started
            liquidEffect = TabLiquidEffect(a.x, a.y, b.x, b.y, session.accentColor, d, lift, started)
            Log.i(TAG, "tab liquid effect: $from -> $to from=(${a.x.toInt()},${a.y.toInt()}) to=(${b.x.toInt()},${b.y.toInt()}) lift=${lift.toInt()} accent=${Integer.toHexString(session.accentColor)}")
            removeCallbacks(effectRunnable)
            postOnAnimation(effectRunnable)
            invalidate()
        }

        private fun buildSlot(context: Context, orig: OrigTabRefs, d: Float, index: Int): SlotViews {
            val slotRoot = FrameLayout(context).apply {
                isClickable = true
                isFocusable = true
            }

            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }

            // 图标 + 角标区域
            val iconBox = FrameLayout(context)
            val iconSize = (24f * d).toInt()
            val mirrorIcon = MirrorIconView(context, orig.iconView)
            mirrorIcon.assetDrawer = { canvas, w, h -> drawAssetTabIcon(canvas, w, h, index) }
            iconBox.addView(
                mirrorIcon,
                FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
            )

            // 数字角标
            val badgeBg = GradientDrawable().apply {
                setColor(0xFFFA5151.toInt())
                cornerRadius = 9f * d
            }
            val badgeView = TextView(context).apply {
                background = badgeBg
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                includeFontPadding = false
                minWidth = (16f * d).toInt()
                val hPad = (4f * d).toInt()
                setPadding(hPad, 0, hPad, 0)
                visibility = View.GONE
            }
            iconBox.addView(
                badgeView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (16f * d).toInt(),
                    Gravity.TOP or Gravity.END
                )
            )

            // 红点
            val dotBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFA5151.toInt())
            }
            val dotView = View(context).apply {
                background = dotBg
                visibility = View.GONE
            }
            val dotSize = (8f * d).toInt()
            iconBox.addView(
                dotView,
                FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                    topMargin = (1f * d).toInt()
                    marginEnd = (4f * d).toInt()
                }
            )

            column.addView(
                iconBox,
                LayoutParams((44f * d).toInt(), (28f * d).toInt())
            )

            val titleView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                setTextColor(session.textPrimary)
            }
            column.addView(
                titleView,
                LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (1f * d).toInt()
                }
            )

            slotRoot.addView(
                column,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )

            slotRoot.setOnClickListener {
                // 直接把点击转发回微信原生 Tab，支持单击切页及消息 Tab 双击跳未读
                runCatching { orig.clickTarget.performClick() }
                post { syncFromOrigin() }
                val act = ViewStateBackup.findActivity(context)
                if (act != null && PageScope.isLauncher(act)) {
                    ThemeEngine.scheduleRefresh(act, "capsuleTab", delayMs = 130L)
                }
            }

            return SlotViews(orig, slotRoot, mirrorIcon, titleView, badgeView, dotView, index)
        }

        /**
         * 主题包 assets.bottomBarIcons 替换底栏图标：选中态优先画 selected 图，否则画 normal 图并可按主题色着色。
         * 返回 false 表示主题包没有该 Tab 的图标资产，退回镜像微信原生 TabIconView。
         */
        private fun drawAssetTabIcon(canvas: Canvas, w: Int, h: Int, index: Int): Boolean {
            val icon = session.bottomBarIcons.getOrNull(index) ?: return false
            if (w <= 0 || h <= 0) return false
            val selected = selectedFlags.getOrElse(index) { false }
            val useSelected = selected && icon.selected != null
            val bmp = if (useSelected) icon.selected!! else icon.normal
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return false
            val color = if (selected) session.accentColor else session.textPrimary
            iconPaint.colorFilter = if (icon.tint) {
                PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            } else {
                null
            }
            val scale = minOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f
            iconDst.set(left, top, left + dw, top + dh)
            canvas.drawBitmap(bmp, null, iconDst, iconPaint)
            return true
        }

        fun updateSession(newSession: ThemeSession) {
            session = newSession
            capsuleDrawable.updateSession(newSession)
            invalidateIcons()
            syncFromOrigin()
        }

        fun invalidateIcons() {
            for (slot in slots) {
                slot.mirrorIcon.invalidate()
                syncTitleColor(slot)
            }
        }

        /** O(1) 仅同步可见性与平移动画，供 PreDraw 每帧快路径调用，零内存分配。 */
        fun syncVisibilityAndTranslationOnly() {
            val origBar = origBarRef.get() ?: return
            val origTy = origBar.translationY
            if (translationY != origTy) {
                translationY = origTy
            }
            val origHidden = origBar.visibility != View.VISIBLE ||
                origBar.height <= 0 ||
                origTy > origBar.height * 0.4f
            val targetVis = if (origHidden) View.INVISIBLE else View.VISIBLE
            if (visibility != targetVis) {
                visibility = targetVis
            }
        }

        fun syncFromOrigin() {
            val origBar = origBarRef.get() ?: return
            // 悬浮胶囊挂载在首页容器内、位于 TestTimeForChatting 聊天滑层之下，
            // 进聊天由聊天层自然遮盖、退回首页第 0 帧即平滑露出（零延迟），
            // 因此不再因聊天层可见而强行隐藏，仅跟随微信原底栏自身可见性与平移动画。
            syncVisibilityAndTranslationOnly()
            if (visibility != View.VISIBLE) return

            // 同步底部安全区（仅消费 navigationBars，不吃键盘高度）
            val lp = layoutParams as? MarginLayoutParams
            if (lp != null) {
                val desiredBottom = resolveNavBarInsetBottom(rootView) + (12f * session.density).toInt()
                if (lp.bottomMargin != desiredBottom) {
                    lp.bottomMargin = desiredBottom
                    layoutParams = lp
                }
            }

            for (slot in slots) {
                slot.mirrorIcon.invalidate()
                val origTitle = slot.orig.titleText
                if (origTitle != null) {
                    val text = origTitle.text
                    if (slot.titleView.text != text) {
                        slot.titleView.text = text
                    }
                    syncTitleColor(slot)
                }

                // 未读数字角标
                val origBadge = slot.orig.badgeText
                val badgeVisible = origBadge != null &&
                    origBadge.visibility == View.VISIBLE &&
                    !origBadge.text.isNullOrBlank()
                if (badgeVisible) {
                    slot.badgeView.text = origBadge!!.text
                    if (slot.badgeView.visibility != View.VISIBLE) {
                        slot.badgeView.visibility = View.VISIBLE
                    }
                } else if (slot.badgeView.visibility != View.GONE) {
                    slot.badgeView.visibility = View.GONE
                }

                // 红点（有数字角标时不再叠红点）
                val origDot = slot.orig.redDot
                val dotVisible = !badgeVisible &&
                    origDot != null &&
                    origDot.visibility == View.VISIBLE
                val targetDotVis = if (dotVisible) View.VISIBLE else View.GONE
                if (slot.dotView.visibility != targetDotVis) {
                    slot.dotView.visibility = targetDotVis
                }
            }
            if (!firstSyncDone) {
                firstSyncDone = true
                if (lastSelectedIndex < 0) {
                    lastSelectedIndex = selectedFlags.indexOfFirst { it }
                }
            }
        }

        private fun syncTitleColor(slot: SlotViews) {
            val origTitle = slot.orig.titleText ?: return
            val origColor = origTitle.currentTextColor
            // 微信选中 Tab 文字呈绿色（高饱和/绿色通道占优），保留主题强调色；未选中统一用主题主色
            val r = Color.red(origColor)
            val g = Color.green(origColor)
            val b = Color.blue(origColor)
            val isSelected = g > r + 24 && g > b + 24
            if (slot.index in selectedFlags.indices && selectedFlags[slot.index] != isSelected) {
                selectedFlags[slot.index] = isSelected
                slot.mirrorIcon.invalidate()
                if (isSelected) {
                    if (firstSyncDone && lastSelectedIndex >= 0 && lastSelectedIndex != slot.index) {
                        startTabSwitch(lastSelectedIndex, slot.index)
                    }
                    lastSelectedIndex = slot.index
                }
            }
            val desired = if (isSelected) session.accentColor else session.textPrimary
            if (slot.titleView.currentTextColor != desired) {
                slot.titleView.setTextColor(desired)
            }
        }
    }
}
