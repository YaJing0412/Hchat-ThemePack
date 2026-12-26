package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * 聊天页全套精准接管模块（兼容独立 ChattingUI 与 LauncherUI 内嵌 TestTimeForChatting）。
 *
 * 参考 DXWeChat 成熟方案彻底解决「对话界面还是微信原样」与「弹键盘/切面板回弹」：
 *  1. Hook TestTimeForChatting.setVisibility + 挂 OnHierarchyChangeListener，
 *     每次从消息列表进入任意会话（含复用会话！）瞬间接管。
 *  2. 直接给聊天滑层的 FrostedContentView 铺 WallpaperDrawable 并彻底关磨砂，
 *     让聊天页自带完整壁纸不露底下消息列表、不露黑/白底。
 *  3. 隐藏 ChattingImageBGView 并登记 KIND_HIDDEN 防回弹。
 *  4. 聊天外层壳子与列表本身透明并登记 GuardRegistry，绝不进入消息行内部，100% 保留微信原生气泡。
 *  5. ChatFooter 深度递归清透（跳过 SmileyPanel/AppPanel/Button）并登记防回弹，
 *     输入框本体套 token 驱动细圆角描边 + 同步输入文字/提示文字对比度。
 */
object ChatPageModule {
    private const val TAG = "YuTheme"

    private val CHAT_CONTAINER_SUFFIXES = arrayOf(
        ".TestTimeForChatting",
        ".SwipeBackLayout",
        ".ChattingUILayout",
        ".ChattingScrollLayout",
        ".MMChattingListView",
        ".ChattingContentLayout",
        ".ChattingAnimFrame",
        ".ChattingListView"
    )

    fun install(classLoader: ClassLoader) {
        hookTestTimeForChatting(classLoader)
        hookChatFooter(classLoader)
        hookChattingLayout(classLoader)
        runCatching { AppPanelModule.install(classLoader) }
        runCatching { EmojiPanelModule.install(classLoader) }
        Log.i(TAG, "ChatPageModule hooks installed")
    }

    /** 入口：对独立 ChattingUI 或 LauncherUI 中已可见的内嵌聊天宿主执行接管。 */
    fun apply(activity: Activity, session: ThemeSession) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        if (PageScope.isChatActivity(activity)) {
            applyToHost(activity, decor, decor, session)
            return
        }
        // LauncherUI：给所有 TestTimeForChatting 节点挂载子视图监听（微信 8.0.x 存在空壳 + 真实滑层两个节点）
        // 只要节点已有子视图（含热切开关后仍处于 GONE 缓存态的聊天层），提前预净化避免下次进聊天首帧闪白
        val ttfcList = ArrayList<View>(3)
        PageScope.collectByClassName(decor, "TestTimeForChatting", ttfcList, maxDepth = 16)
        var applied = false
        for (item in ttfcList) {
            val vg = item as? ViewGroup ?: continue
            GuardRegistry.watchOverlayOnce(decor, vg, isChatContainer = true)
            if (vg.childCount > 0) {
                applyToHost(activity, decor, vg, session)
                applied = true
            }
        }
        if (!applied) {
            val visibleHost = PageScope.findVisibleChatHost(decor) ?: return
            applyToHost(activity, decor, visibleHost, session)
        }
    }

    /** 对具体聊天宿主（TestTimeForChatting 或独立 ChattingUI DecorView）完整铺壁纸、清壳子、改底栏。 */
    fun applyToHost(activity: Activity, decor: ViewGroup, host: ViewGroup, session: ThemeSession) {
        // 1. 聊天滑层内的 FrostedContentView：关磨砂 + 直接铺 WallpaperDrawable 作自身背景
        //    确保侧滑进/退场动画第 0 帧即自带满屏壁纸，绝不露出下方首页消息列表
        val frostedList = ArrayList<View>(3)
        PageScope.collectByClassName(host, "FrostedContentView", frostedList, maxDepth = 8)
        for (f in frostedList) {
            val vg = f as? ViewGroup ?: continue
            PageBackdropModule.disableFrostedOverlay(vg)
            val cur = vg.background
            if (cur is WallpaperDrawable) {
                cur.updateSession(session)
            } else {
                ViewStateBackup.setBackground(vg, WallpaperDrawable(session), activity)
            }
            if (vg.willNotDraw()) vg.setWillNotDraw(false)
            GuardRegistry.register(decor, vg, GuardRegistry.KIND_WALLPAPER_FROSTED)
        }

        // 2. 聊天页顶栏 ActionBarContainer + 顶栏文字对比度
        val actionBars = ArrayList<View>(2)
        PageScope.collectByClassName(host, "ActionBarContainer", actionBars, maxDepth = 10)
        for (bar in actionBars) {
            PageBackdropModule.styleActionBar(activity, decor, bar, session)
            TextStyler.applyTree(bar, activity, session, maxDepth = 8)
        }

        // 3. 隐藏微信默认聊天背景图（ChattingImageBGView）并锁定防回弹
        val bgViews = ArrayList<View>(2)
        PageScope.collectByClassName(host, "ChattingImageBGView", bgViews, maxDepth = 14)
        for (bg in bgViews) {
            ViewStateBackup.hideBackdropView(bg, activity)
            GuardRegistry.register(decor, bg, GuardRegistry.KIND_HIDDEN)
        }

        // 4. 清理聊天外层结构容器与列表壳子（绝不进入消息行内部，完全保留原生气泡！）
        cleanChatShellTree(host, activity, decor, depth = 0)

        // 5. ChatFooter 深度清透 + 输入框描边与文字对比度
        val footers = ArrayList<View>(2)
        PageScope.collectByClassName(host, "ChatFooter", footers, maxDepth = 14)
        for (footer in footers) {
            styleChatFooter(activity, decor, footer, session)
        }

        // 6. 聊天气泡主题化：替换 MMNeat7extView 的气泡背景（图片九宫格 / 主题色圆角）与文字颜色
        runCatching { ChatBubbleModule.applyToHost(activity, decor, host, session) }
            .onFailure { Log.w(TAG, "ChatBubbleModule failed: ${it.message}") }

        // 7. 加号面板主题化：面板玻璃底 + 图标磁贴 + 主题包可替换图标
        runCatching { AppPanelModule.applyToHost(activity, decor, host, session) }
            .onFailure { Log.w(TAG, "AppPanelModule failed: ${it.message}") }

        // 8. 表情面板主题化：玻璃面板底 + 分类栏图标/选中底片 + 文本色
        runCatching { EmojiPanelModule.applyToHost(activity, decor, host, session) }
            .onFailure { Log.w(TAG, "EmojiPanelModule failed: ${it.message}") }
    }

    /** PreDraw 慢路径（160ms）轻量化巡检：仅盯紧 ChatFooter 与 ChattingImageBGView，不重扫整树。 */
    fun syncFooterQuick(activity: Activity, decor: ViewGroup, host: ViewGroup, session: ThemeSession) {
        val bgViews = ArrayList<View>(2)
        PageScope.collectByClassName(host, "ChattingImageBGView", bgViews, maxDepth = 12)
        for (bg in bgViews) {
            if (bg.alpha != 0f || bg.visibility == View.VISIBLE) {
                ViewStateBackup.hideBackdropView(bg, activity)
                GuardRegistry.register(decor, bg, GuardRegistry.KIND_HIDDEN)
            }
        }
        val footers = ArrayList<View>(2)
        PageScope.collectByClassName(host, "ChatFooter", footers, maxDepth = 14)
        for (footer in footers) {
            if (footer.visibility == View.VISIBLE) {
                styleChatFooter(activity, decor, footer, session)
                // 加号面板兜底补刷：面板懒加载/切页/复用后 160ms 内完成主题化
                runCatching { AppPanelModule.refresh(footer, activity, decor, session) }
                // 表情面板兜底补刷：从加号面板切回表情、软键盘收放后 160ms 内完成主题化
                runCatching { EmojiPanelModule.refresh(footer, activity, decor, session) }
            }
        }
        // 聊天气泡兜底补刷：新挂载/滚入的消息行未走 RecyclerView Hook 时在这里补上
        runCatching { ChatBubbleModule.refreshVisible(host, activity, decor, session) }
    }

    private fun cleanChatShellTree(v: View, activity: Activity, decor: ViewGroup, depth: Int) {
        if (depth > 12) return
        if (v.getTag(Tags.BACKGROUND_VIEW) == true || v.getTag(Tags.FLOATING_BAR) == true) return
        val n = v.javaClass.name

        // 绝不踏入底栏（由 styleChatFooter 专用处理）和消息气泡子树
        if (n.endsWith(".ChatFooter") || n.contains("ChattingItem") || n.contains("BubbleCornorLayout")) {
            return
        }
        if (n.endsWith(".ActionBarContainer")) return

        if (PageBackdropModule.isSystemBarScrimLayout(v)) {
            PageBackdropModule.clearEdgeToEdgeSystemBars(v, activity)
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_EDGE_BAR)
        } else if (n.endsWith(".MMWeUIBounceView") || n.endsWith(".WeUIBounceViewV2")) {
            PageBackdropModule.clearBounceViewColors(v)
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_BOUNCE)
        } else if (CHAT_CONTAINER_SUFFIXES.any { n.endsWith(it) }) {
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
        } else if (n.endsWith(".ChatFooterCustom")) {
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
        }

        // 聊天消息列表本身清透后立刻返回，绝不碰内部消息行与原生气泡！
        if (v is AbsListView) {
            ListSurfaceHelper.cleanAbsListView(v, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            return
        }
        if (n.endsWith(".RecyclerView") || n.endsWith(".WxRecyclerView") ||
            n.endsWith(".MMChattingListView") || n.endsWith(".ChattingListView")
        ) {
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            return
        }

        if (v is ViewGroup) {
            if (ListSurfaceHelper.sanitizeContainerBg(v, activity, allowComplex = depth >= 1, minWidthDp = 120f)) {
                GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            }
            for (i in 0 until v.childCount) {
                cleanChatShellTree(v.getChildAt(i) ?: continue, activity, decor, depth + 1)
            }
        } else if (v !is ImageView && v !is TextView) {
            val dp = v.resources.displayMetrics.density
            if (v.width > (120 * dp).toInt() && v.height > (6 * dp).toInt() &&
                ListSurfaceHelper.isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            }
        }
    }

    /** ChatFooter 深度清透 + 输入框本体 token 细描边（对标 DXWeChat clearChatFooterInputRow）。 */
    fun styleChatFooter(activity: Activity?, decor: ViewGroup?, footer: View, session: ThemeSession) {
        ViewStateBackup.setSentinelBg(footer, Color.TRANSPARENT, activity)
        GuardRegistry.register(decor, footer, GuardRegistry.KIND_TRANSPARENT)
        if (footer !is ViewGroup) return

        val dp = footer.resources.displayMetrics.density

        // 1. 先定位输入框外框，防止下一步递归清容器时把描边覆盖掉
        val editTexts = ArrayList<EditText>(2)
        collectEditTexts(footer, editTexts, depth = 0)
        val outlineHosts = HashSet<View>(2)
        for (et in editTexts) {
            ViewStateBackup.setSentinelBg(et, Color.TRANSPARENT, activity)
            GuardRegistry.register(decor, et, GuardRegistry.KIND_TRANSPARENT)
            TextStyler.styleEditText(et, activity, session)

            val host = findInputOutlineHost(et, footer) ?: et
            outlineHosts.add(host)
            if (host !== et) {
                var cur = et.parent as? View
                while (cur != null && cur !== host) {
                    ViewStateBackup.setSentinelBg(cur, Color.TRANSPARENT, activity)
                    GuardRegistry.register(decor, cur, GuardRegistry.KIND_TRANSPARENT)
                    cur = cur.parent as? View
                }
            }
            val curBg = host.background
            if (curBg is InputOutlineDrawable) {
                curBg.updateSession(session)
            } else {
                ViewStateBackup.setBackground(host, InputOutlineDrawable(session), activity)
            }
            GuardRegistry.register(decor, host, GuardRegistry.KIND_INPUT_OUTLINE)
        }

        // 2. 深度递归清理 ChatFooter 内所有输入条壳子的中性白/灰/黑底（不动表情面板/加号面板/按钮）
        fun walkFooter(node: View, depth: Int) {
            if (depth > 14) return
            val name = node.javaClass.name
            if (name.endsWith(".ChatFooterBottom") ||
                name.endsWith(".SmileyPanelImpl") ||
                name.contains("SmileyPanel") ||
                name.endsWith(".AppPanel")
            ) {
                return
            }
            if (node is EditText) return
            if (node is Button) return

            if (node in outlineHosts) {
                // 保留输入框外框的 InputOutlineDrawable，但继续深入清理内部右侧麦克风前的白色渐变遮罩
                if (node is ViewGroup) {
                    for (i in 0 until node.childCount) {
                        walkFooter(node.getChildAt(i) ?: continue, depth + 1)
                    }
                }
                return
            }

            if (node is TextView) {
                if (ListSurfaceHelper.isNeutralDrawable(node.background, allowComplex = true)) {
                    ViewStateBackup.setSentinelBg(node, Color.TRANSPARENT, activity)
                    GuardRegistry.register(decor, node, GuardRegistry.KIND_TRANSPARENT)
                }
                if (activity != null) {
                    TextStyler.applySingleText(node, activity, session)
                }
                return
            }
            if (node is ImageView) {
                if (node.background != null && ListSurfaceHelper.isNeutralDrawable(node.background, allowComplex = true)) {
                    ViewStateBackup.setSentinelBg(node, Color.TRANSPARENT, activity)
                    GuardRegistry.register(decor, node, GuardRegistry.KIND_TRANSPARENT)
                }
                val src = node.drawable
                if (src != null && (src is android.graphics.drawable.GradientDrawable ||
                        src is android.graphics.drawable.ColorDrawable) &&
                    ListSurfaceHelper.isNeutralDrawable(src, allowComplex = true)
                ) {
                    ViewStateBackup.hideBackdropView(node, activity)
                    GuardRegistry.register(decor, node, GuardRegistry.KIND_HIDDEN)
                }
                return
            }
            if (node is ViewGroup) {
                if (node.background !is TransparentSentinelDrawable && node.background !is InputOutlineDrawable) {
                    ViewStateBackup.setSentinelBg(node, Color.TRANSPARENT, activity)
                    GuardRegistry.register(decor, node, GuardRegistry.KIND_TRANSPARENT)
                }
                for (i in 0 until node.childCount) {
                    walkFooter(node.getChildAt(i) ?: continue, depth + 1)
                }
            } else {
                if (node.height <= (2 * dp).toInt() && node.width > (120 * dp).toInt()) {
                    val lineCol = if (session.isLightTheme) 0x1F000000 else 0x26FFFFFF
                    ViewStateBackup.setSentinelBg(node, lineCol, activity)
                } else if (node.background != null &&
                    (node.background is android.graphics.drawable.BitmapDrawable ||
                        ListSurfaceHelper.isNeutralDrawable(node.background, allowComplex = true))
                ) {
                    // 清理输入行内纯 View 的中性背景与语音转文字麦克风旁白色羽化渐变遮罩(BitmapDrawable)
                    ViewStateBackup.setSentinelBg(node, Color.TRANSPARENT, activity)
                    GuardRegistry.register(decor, node, GuardRegistry.KIND_TRANSPARENT)
                }
            }
        }
        walkFooter(footer, 0)
    }

    private fun collectEditTexts(v: View, out: MutableList<EditText>, depth: Int) {
        if (depth > 12) return
        if (v is EditText) {
            out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectEditTexts(v.getChildAt(i) ?: continue, out, depth + 1)
            }
        }
    }

    private fun findInputOutlineHost(et: EditText, footer: View): View? {
        var cur: View? = et.parent as? View
        var best: View? = null
        repeat(4) {
            val c = cur ?: return best
            if (c === footer) return best
            val n = c.javaClass.name
            if (n.endsWith(".MaxHeightScrollView") || n.endsWith(".MMFlexEditText")) {
                best = c
            } else if (best != null && c is ViewGroup && c.width > 0 && footer.width > 0 &&
                c.width < footer.width * 0.85f
            ) {
                best = c
            }
            cur = c.parent as? View
        }
        return best
    }

    // ── 定向精准 Hook（不触碰全局 View 基类）──────────────────────────────────

    /** 核心入口：微信 8.0.x 从首页进入内嵌聊天会切 TestTimeForChatting.setVisibility(VISIBLE)。 */
    private fun hookTestTimeForChatting(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClassIfExists(
            "com.tencent.mm.ui.tools.TestTimeForChatting", classLoader
        ) ?: return
        runCatching {
            XposedBridge.hookAllMethods(cls, "setVisibility", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val host = param.thisObject as? ViewGroup ?: return
                    val act = ViewStateBackup.findActivity(host.context) ?: return
                    if (!PageScope.isSupportedActivity(act)) return
                    val decor = act.window?.decorView as? ViewGroup ?: return
                    val session = ThemeEngine.session ?: return
                    val vis = param.args.getOrNull(0) as? Int ?: return

                    GuardRegistry.installOnActivity(act)
                    GuardRegistry.watchOverlayOnce(decor, host, isChatContainer = true)

                    if (vis == View.VISIBLE) {
                        applyToHost(act, decor, host, session)
                        FloatingBottomBarModule.syncQuick(decor)
                        host.post {
                            if (ThemeEngine.isActive() && !act.isFinishing && !act.isDestroyed && host.visibility == View.VISIBLE) {
                                ThemeEngine.session?.let { s -> applyToHost(act, decor, host, s) }
                            }
                        }
                        host.postDelayed({
                            if (ThemeEngine.isActive() && !act.isFinishing && !act.isDestroyed && host.visibility == View.VISIBLE) {
                                ThemeEngine.session?.let { s -> applyToHost(act, decor, host, s) }
                            }
                        }, 140L)
                    } else {
                        // 退出聊天回首页：立即同步悬浮底栏未读状态，无需等待延迟
                        FloatingBottomBarModule.syncQuick(decor)
                    }
                }
            })
        }.onFailure { Log.w(TAG, "hook TestTimeForChatting failed: ${it.message}") }
    }

    private fun hookChatFooter(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClassIfExists(
            "com.tencent.mm.pluginsdk.ui.chat.ChatFooter", classLoader
        ) ?: return
        runCatching {
            val hook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val footer = param.thisObject as? View ?: return
                    val act = ViewStateBackup.findActivity(footer.context) ?: return
                    if (!PageScope.isSupportedActivity(act)) return
                    val decor = act.window?.decorView as? ViewGroup
                    val session = ThemeEngine.session ?: return
                    styleChatFooter(act, decor, footer, session)
                }
            }
            XposedBridge.hookAllMethods(cls, "onAttachedToWindow", hook)
            XposedBridge.hookAllMethods(cls, "setVisibility", hook)
        }.onFailure { Log.w(TAG, "hook ChatFooter failed: ${it.message}") }
    }

    private fun hookChattingLayout(classLoader: ClassLoader) {
        val candidates = arrayOf(
            "com.tencent.mm.ui.chatting.ChattingUILayout",
            "com.tencent.mm.ui.chatting.view.MMChattingListView"
        )
        for (name in candidates) {
            val cls = XposedHelpers.findClassIfExists(name, classLoader) ?: continue
            runCatching {
                XposedBridge.hookAllMethods(cls, "onAttachedToWindow", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!ThemeEngine.isActive()) return
                        val v = param.thisObject as? View ?: return
                        val act = ViewStateBackup.findActivity(v.context) ?: return
                        if (!PageScope.isSupportedActivity(act)) return
                        ThemeEngine.scheduleRefresh(act, "chatAttach", delayMs = 30L)
                    }
                })
            }
        }
    }
}
