package com.yutheme.core

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * 全局 View Hook（一次性安装，事件驱动，不做每帧扫描）：
 *
 *  - 拦截 setBackground*：被标记为 CLEAR 的页面容器/被标记为 CARD 的列表行，微信再刷白底/置空都会被挡下；
 *    ActionBarContainer 等结构类按类名默认清背景。
 *  - onAttachedToWindow：RecyclerView/ListView 新行一挂上就套卡片（不等下一帧 onLayout）。
 *  - AbsListView / RecyclerView 的 onLayout：布局完成后补一次行样式（拿到宽高后清内部底板）。
 *  - setVisibility：页面容器显示（切 tab）时触发一次页面刷新。
 *  - FrostedContentView.setFrostedColor：强制透明，别盖住我们的背景层。
 *  - TextView.setTextColor：消息气泡文字颜色（气泡背景被替换后）。
 */
object ViewHooks {
    private const val TAG = "YuTheme"

    const val POLICY_NONE = 0
    const val POLICY_CLEAR = 1
    const val POLICY_CARD = 2
    const val POLICY_BAR_TOP = 4
    const val POLICY_BAR_BOTTOM = 5
    const val POLICY_BAR_FOOTER = 6

    private val mainHandler = Handler(Looper.getMainLooper())
    private val skipSetBackground = ThreadLocal<Boolean>()

    fun install(classLoader: ClassLoader) {
        hookSetBackground()
        hookAttachAndVisibility()
        hookLists(classLoader)
        hookFrosted(classLoader)
        hookHiddenOverlays(classLoader)
        hookTextColor()
        hookNeatText(classLoader)
        hookWindowColors()
        hookBounce(classLoader)
        hookNavBarLight()
        Log.i(TAG, "view hooks installed")
    }

    // ── 设置背景拦截 ──────────────────────────────────────────────────────────

    private fun hookSetBackground() {
        try {
            XposedBridge.hookAllMethods(View::class.java, "setBackground", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val incoming = param.args.getOrNull(0) as? Drawable
                    val replaced = resolveForView(view, incoming) ?: if (incoming != null) null else return
                    if (replaced !== incoming) param.args[0] = replaced
                }
            })
            XposedBridge.hookAllMethods(View::class.java, "setBackgroundDrawable", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val incoming = param.args.getOrNull(0) as? Drawable
                    val replaced = resolveForView(view, incoming) ?: if (incoming != null) null else return
                    if (replaced !== incoming) param.args[0] = replaced
                }
            })
            XposedBridge.hookAllMethods(View::class.java, "setBackgroundColor", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val policy = policyOf(view)
                    if (policy == POLICY_BAR_TOP || policy == POLICY_BAR_BOTTOM || policy == POLICY_BAR_FOOTER) {
                        param.setResult(null)
                        val session = ThemeEngine.session ?: return
                        val style = when (policy) {
                            POLICY_BAR_TOP -> GlassBarDrawable.STYLE_TOP
                            POLICY_BAR_BOTTOM -> GlassBarDrawable.STYLE_BOTTOM
                            else -> GlassBarDrawable.STYLE_FOOTER
                        }
                        val key = session.styleKey + ":bar" + style
                        val cur = view.background
                        if (cur !is GlassBarDrawable || cur.styleKey != key) {
                            view.background = GlassBarDrawable(session, style)
                        }
                        return
                    }
                    if (policy == POLICY_CLEAR || policy == POLICY_CARD) {
                        param.args[0] = 0
                    }
                }
            })
            XposedBridge.hookAllMethods(View::class.java, "setBackgroundResource", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val policy = policyOf(view)
                    if (policy == POLICY_BAR_TOP || policy == POLICY_BAR_BOTTOM || policy == POLICY_BAR_FOOTER) {
                        param.setResult(null)
                        val session = ThemeEngine.session ?: return
                        val style = when (policy) {
                            POLICY_BAR_TOP -> GlassBarDrawable.STYLE_TOP
                            POLICY_BAR_BOTTOM -> GlassBarDrawable.STYLE_BOTTOM
                            else -> GlassBarDrawable.STYLE_FOOTER
                        }
                        val key = session.styleKey + ":bar" + style
                        val cur = view.background
                        if (cur !is GlassBarDrawable || cur.styleKey != key) {
                            view.background = GlassBarDrawable(session, style)
                        }
                        return
                    }
                    if (policy == POLICY_CLEAR || policy == POLICY_CARD) {
                        param.args[0] = 0
                    }
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "hook setBackground failed: ${t.message}")
        }
    }

    /** 返回要替换进去的 Drawable；null 表示强制清空；与 incoming 相同表示不改。 */
    private fun resolveForView(view: View, incoming: Drawable?): Drawable? {
        if (!ThemeEngine.isActive()) return incoming
        val session = ThemeEngine.session ?: return incoming
        val policy = policyOf(view)
        if (policy == POLICY_CLEAR) return null
        if (policy == POLICY_CARD) {
            if (incoming is GlassCardDrawable && incoming.styleKey == session.styleKey + ":card") return incoming
            return GlassCardDrawable(session)
        }
        if (policy == POLICY_BAR_TOP || policy == POLICY_BAR_BOTTOM || policy == POLICY_BAR_FOOTER) {
            val style = when (policy) {
                POLICY_BAR_TOP -> GlassBarDrawable.STYLE_TOP
                POLICY_BAR_BOTTOM -> GlassBarDrawable.STYLE_BOTTOM
                else -> GlassBarDrawable.STYLE_FOOTER
            }
            val key = session.styleKey + ":bar" + style
            if (incoming is GlassBarDrawable && incoming.styleKey == key) return incoming
            return GlassBarDrawable(session, style)
        }
        // 气泡替换（聊天气泡：NeatTextView / TextView）
        val bubble = BubbleStyler.intercept(view, incoming)
        return bubble ?: incoming
    }

    fun policyOf(view: View): Int {
        val tagged = view.getTag(Tags.POLICY)
        if (tagged is Int) return tagged
        return classDefaultPolicy(view.javaClass.name)
    }

    private fun classDefaultPolicy(name: String): Int {
        if (name == "androidx.appcompat.widget.ActionBarContainer") return POLICY_BAR_TOP
        if (name.contains("LauncherUIBottomTabView")) return POLICY_BAR_BOTTOM
        if (name.endsWith(".ChatFooter") || name == "ChatFooter") return POLICY_BAR_FOOTER
        if (name.contains("NestedBounceView")) return POLICY_CLEAR
        return if (isStructuralClass(name)) POLICY_CLEAR else POLICY_NONE
    }

    fun isStructuralClass(name: String): Boolean {
        if (name.endsWith(".FrostedContentView") || name.endsWith("FrostedContentView")) return true
        val keys = arrayOf(
            "FirstScreenFrameLayout", "LayoutListenerView", "MMWeUIBounceView", "WeUIBounceView",
            "EdgeToEdgeWrapperLayout", "DrawStatusBarFrameLayout",
            "NestedScrollView", "ChattingImageBGView", "ChattingUILayout", "ChattingScrollLayout",
            "MMChattingListView", "TaskBarBottomView", "AppBrandDesktopContainerView"
        )
        for (k in keys) if (name.contains(k)) return true
        return false
    }

    // ── attach / visibility ──────────────────────────────────────────────────

    private fun hookAttachAndVisibility() {
        try {
            XposedBridge.hookAllMethods(View::class.java, "onAttachedToWindow", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!ThemeEngine.isActive()) return
                    // 页面容器一挂上窗口就立刻铺好壁纸层，别等 60ms 节流后的 refresh ——
                    // 否则聊天页滑入的第一帧是透明的，会透出底下的首页（"点进聊天闪一帧首页"）。
                    val n = view.javaClass.name
                    if (view is ViewGroup && n.endsWith("FrostedContentView")) {
                        PageDecorator.onContainerAttached(view)
                    }
                    RowStyler.onViewAttached(view)
                    BubbleStyler.onAttached(view)
                }
            })
            XposedBridge.hookAllMethods(View::class.java, "setVisibility", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!ThemeEngine.isActive()) return
                    if (view.getTag(Tags.HIDE_FORCE) != null && param.args.getOrNull(0) == View.VISIBLE) {
                        param.args[0] = View.INVISIBLE
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val vis = param.args.getOrNull(0) as? Int ?: return
                    if (vis != View.VISIBLE) return
                    if (!ThemeEngine.isActive()) return
                    val name = view.javaClass.name
                    if (isStructuralClass(name) || name.contains("RecyclerView") ||
                        name.endsWith("ListView") || name.contains("ViewPager")
                    ) {
                        PageDecorator.scheduleRefresh("visibility:" + name.substringAfterLast('.'))
                    }
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "hook attach/visibility failed: ${t.message}")
        }
    }

    // ── 列表 ─────────────────────────────────────────────────────────────────

    private fun hookLists(classLoader: ClassLoader) {
        val layoutHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? ViewGroup ?: return
                if (!ThemeEngine.isActive()) return
                RowStyler.onListLayout(view)
            }
        }
        try {
            XposedBridge.hookAllMethods(AbsListView::class.java, "onLayout", layoutHook)
            XposedBridge.hookAllMethods(android.widget.ListView::class.java, "onLayout", layoutHook)
            XposedBridge.hookAllMethods(android.widget.GridView::class.java, "onLayout", layoutHook)
        } catch (t: Throwable) {
            Log.w(TAG, "hook AbsListView failed: ${t.message}")
        }
        try {
            val rv = XposedHelpers.findClassIfExists("androidx.recyclerview.widget.RecyclerView", classLoader)
            if (rv != null) {
                XposedBridge.hookAllMethods(rv, "onLayout", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? ViewGroup ?: return
                        if (!ThemeEngine.isActive()) return
                        RowStyler.onListLayout(view)
                    }
                })
            }
        } catch (t: Throwable) {
            Log.w(TAG, "hook RecyclerView failed: ${t.message}")
        }
    }

    // ── 隐藏下拉浮层（TaskBarBottomView 等）────────────────────────────────────

    /**
     * TaskBarBottomView 是下拉时的底部副本，常态微信用 setAlpha 动画让它退回 0。
     * 原生微信靠状态栏 #EDEDED 遮住它露出的 21px；我们把状态栏透明后它会露一条白带，
     * 所以在 setAlpha 入口直接压回 0。
     */
    private fun hookHiddenOverlays(classLoader: ClassLoader) {
        // TaskBarBottomView 是自绘 View（下拉底栏把手），直接禁止它绘制，避免顶部露白
        try {
            val cls = XposedHelpers.findClassIfExists(
                "com.tencent.mm.plugin.taskbar.ui.TaskBarBottomView", classLoader
            )
            if (cls != null) {
                val hook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (ThemeEngine.isActive()) param.setResult(null)
                    }
                }
                XposedBridge.hookAllMethods(cls, "draw", hook)
                XposedBridge.hookAllMethods(cls, "onDraw", hook)
                Log.i(TAG, "TaskBarBottomView draw blocked")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "hook TaskBarBottomView draw failed: ${t.message}")
        }
        try {
            XposedBridge.hookAllMethods(View::class.java, "setAlpha", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val v = param.thisObject as? View ?: return
                    val n = v.javaClass.name
                    if (n.contains("TaskBarBottomView") || n.contains("AppBrandDesktopContainerView")) {
                        param.args[0] = 0f
                    }
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "hook hidden overlays failed: ${t.message}")
        }
    }

    // ── FrostedContentView ───────────────────────────────────────────────────

    private fun hookFrosted(classLoader: ClassLoader) {
        try {
            val clazz = XposedHelpers.findClassIfExists("com.tencent.mm.ui.FrostedContentView", classLoader)
                ?: return
            XposedBridge.hookAllMethods(clazz, "setFrostedColor", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    // 微信自己的磨砂底色 → 强制全透明，交给我们的背景层
                    if (param.args.isNotEmpty() && param.args[0] is Int) param.args[0] = 0
                }
            })
            Log.i(TAG, "FrostedContentView hooked")
        } catch (t: Throwable) {
            Log.w(TAG, "hook FrostedContentView failed: ${t.message}")
        }
    }

    // ── TextView.setTextColor（气泡文字）─────────────────────────────────────

    /**
     * 状态栏 / 导航栏颜色：微信首页等页面会调 Window.setStatusBarColor(#EDEDED) 把顶部刷成一条白灰带，
     * 覆盖在我们的壁纸之上。这里统一压成透明，让壁纸露出来。
     */
    private fun hookWindowColors() {
        try {
            val cls = XposedHelpers.findClass("com.android.internal.policy.PhoneWindow", null)
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val c = param.args.getOrNull(0) as? Int ?: return
                    if (c != 0 && (c ushr 24) != 0) {
                        param.args[0] = 0
                    }
                }
            }
            XposedBridge.hookAllMethods(cls, "setStatusBarColor", hook)
            XposedBridge.hookAllMethods(cls, "setNavigationBarColor", hook)
            Log.i(TAG, "window color hooks installed")
        } catch (t: Throwable) {
            Log.w(TAG, "hook window colors failed: ${t.message}")
        }
    }

    /**
     * 下拉回弹底色（Weave 同款思路）：WeUIBounceViewV2 里 5 个 set*BgColor 会在下拉/回弹时
     * 把页面底色渐变成深色，导致「下滑时首页变色」。这里全部压成透明，让壁纸保持不变。
     */
    private fun hookBounce(classLoader: ClassLoader) {
        try {
            val cls = XposedHelpers.findClassIfExists(
                "com.tencent.mm.ui.widget.pulldown.WeUIBounceViewV2", classLoader
            ) ?: run { Log.i(TAG, "WeUIBounceViewV2 not found"); return }
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    for (i in param.args.indices) {
                        if (param.args[i] is Int) param.args[i] = 0
                    }
                }
            }
            for (n in arrayOf(
                "setEnd2StartBgColor", "setBgColor", "setStart2EndBgColorByActionBar",
                "setEnd2StartBgColorByNavigationBar", "setStart2EndBgColor"
            )) {
                XposedBridge.hookAllMethods(cls, n, hook)
            }
            // MMWeUIBounceView 的自绘底色字段
            val cls2 = XposedHelpers.findClassIfExists(
                "com.tencent.mm.ui.widget.pulldown.MMWeUIBounceView", classLoader
            )
            if (cls2 != null) {
                val h2 = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        for (i in param.args.indices) {
                            if (param.args[i] is Int) param.args[i] = 0
                            else if (param.args[i] is android.graphics.drawable.Drawable) {
                                param.args[i] = android.graphics.drawable.ColorDrawable(0)
                            }
                        }
                    }
                }
                for (n in arrayOf("setMEnd2StartBg", "setMStart2EndBg", "setMEnd2StartBgColor", "setMStart2EndBgColor")) {
                    XposedBridge.hookAllMethods(cls2, n, h2)
                }
            }
            Log.i(TAG, "bounce bg color hooks installed")
        } catch (t: Throwable) {
            Log.w(TAG, "hook bounce failed: ${t.message}")
        }
    }

    /** 去掉 LIGHT_NAVIGATION_BAR：否则聊天页底部导航区会被系统画成一条 #F7F7F7 白带。 */
    private fun hookNavBarLight() {
        try {
            XposedBridge.hookAllMethods(View::class.java, "setSystemUiVisibility", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val v = param.args.getOrNull(0) as? Int ?: return
                    if (v and 0x10 != 0) param.args[0] = v and 0x10.inv()
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "hook setSystemUiVisibility failed: ${t.message}")
        }
        try {
            val wic = XposedHelpers.findClass("android.view.WindowInsetsController", null)
            XposedBridge.hookAllMethods(wic, "setSystemBarsAppearance", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val a = param.args.getOrNull(0) as? Int ?: return
                    if (a and 0x10 != 0) param.args[0] = a and 0x10.inv()
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "hook WindowInsetsController failed: ${t.message}")
        }
    }

    private fun hookTextColor() {
        try {
            XposedBridge.hookAllMethods(TextView::class.java, "setTextColor", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val tv = param.thisObject as? TextView ?: return
                    if (skipSetBackground.get() == true) return
                    val desired = BubbleStyler.forcedTextColor(tv) ?: return
                    val arg = param.args.getOrNull(0)
                    when (arg) {
                        is Int -> if (arg != desired) param.args[0] = desired
                        is ColorStateList -> param.args[0] = ColorStateList.valueOf(desired)
                    }
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "hook setTextColor failed: ${t.message}")
        }
    }

    fun runWithoutTextHook(block: () -> Unit) {
        skipSetBackground.set(true)
        try {
            block()
        } finally {
            skipSetBackground.set(false)
        }
    }

    fun isInInternalSet(): Boolean = skipSetBackground.get() == true

    /** NeatTextView（聊天气泡本体，直接继承 View）的文字颜色也要拦住，否则微信会把它改回原色。 */
    private fun hookNeatText(classLoader: ClassLoader) {
        try {
            val clazz = XposedHelpers.findClassIfExists(
                "com.tencent.neattextview.textview.view.NeatTextView", classLoader
            ) ?: return
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive() || isInInternalSet()) return
                    val v = param.thisObject as? View ?: return
                    val desired = BubbleStyler.forcedOwnerColor(v, null) ?: return
                    val arg = param.args.getOrNull(0)
                    if (arg is Int && arg != desired) param.args[0] = desired
                }
            }
            XposedBridge.hookAllMethods(clazz, "setTextColor", hook)
            XposedBridge.hookAllMethods(clazz, "setLinkTextColor", hook)
            Log.i(TAG, "NeatTextView hooked")
        } catch (t: Throwable) {
            Log.w(TAG, "hook NeatTextView failed: ${t.message}")
        }
    }
}
