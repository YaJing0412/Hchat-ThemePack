package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.AbsListView
import android.widget.ImageView
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import com.yutheme.theme.IconKeys
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference

/**
 * 悬浮毛玻璃弹出菜单模块（右上角 + 号菜单等顶部下拉弹窗）：
 *
 * 与底栏 FloatingCapsuleDrawable 共享同一套视觉语言：
 *  1. 清除 PopupWindow 自身与外壳自带的深灰带尖角 .9.png 背景，去掉孤立深灰小三角；
 *  2. 为菜单主体容器挂载按宿主全屏坐标像素对齐的 FloatingGlassPopupDrawable（16dp 圆角 + 55% 磨砂乳白 + 细白高光描边）；
 *  3. 浅色主题下将微信原本的纯白菜单图标（WeImageView / ImageView）同步染为深色 textPrimary，文字设为 textPrimary，
 *     深灰分割线改为极淡细线，并挂载子视图监听确保首帧与复用行同样生效。
 */
object PopupMenuModule {
    private const val TAG = "YuTheme"

    private val PLUS_MENU_KEYWORDS = arrayOf(
        "发起群聊", "添加朋友", "扫一扫", "收付款", "帮助与反馈",
        "New Chat", "Add Contacts", "Scan", "Money"
    )

    fun install() {
        runCatching {
            val showHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive()) return
                    val popup = param.thisObject as? PopupWindow ?: return
                    val session = ThemeEngine.session ?: return
                    val anchor = param.args.getOrNull(0) as? View
                    val content = popup.contentView ?: return
                    val act = ViewStateBackup.findActivity(anchor?.context)
                        ?: ViewStateBackup.findActivity(content.context)
                        ?: return
                    if (!PageScope.isSupportedActivity(act)) return
                    if (!isTargetPopupMenu(popup, content, anchor, act)) return

                    stylePopupMenu(popup, content, act, session)
                }
            }
            XposedBridge.hookAllMethods(PopupWindow::class.java, "showAsDropDown", showHook)
            XposedBridge.hookAllMethods(PopupWindow::class.java, "showAtLocation", showHook)
            Log.i(TAG, "PopupMenuModule hooks installed")
        }.onFailure { Log.w(TAG, "install PopupMenuModule failed: ${it.message}") }
    }

    /**
     * 精准识别微信右上角「+」号下拉菜单（及同源顶部下拉列表菜单），避免误伤聊天气泡长按条、输入法或提示弹窗。
     */
    private fun isTargetPopupMenu(
        popup: PopupWindow,
        content: View,
        anchor: View?,
        act: Activity
    ): Boolean {
        val list = findMenuList(content) ?: return false

        // 1. 文本命中（若列表已挂载子项）
        if (containsPlusMenuText(content)) return true

        // 2. 首页右上角 + 号菜单：MMListPopupWindow / DropDownListView 在 showAsDropDown 当帧可能尚未 inflate 子项
        if (PageScope.isLauncher(act)) {
            val dm = content.resources.displayMetrics
            val dp = dm.density
            val pw = popup.width
            // 微信 + 号菜单宽度约 140~220dp（或 WRAP_CONTENT）
            val validWidth = pw == ViewGroup.LayoutParams.WRAP_CONTENT ||
                (pw in (110 * dp).toInt()..(260 * dp).toInt())
            // 锚点位于顶部栏区域（y < 140dp）或 popup 类名含 MM/Popup/List
            val anchorInTopBar = if (anchor != null && anchor.isAttachedToWindow) {
                val loc = IntArray(2)
                anchor.getLocationOnScreen(loc)
                loc[1] < (140 * dp).toInt()
            } else {
                true
            }
            val listName = list.javaClass.name
            val looksLikeWeChatDropDown = listName.contains("DropDownListView") ||
                listName.contains("MMListPopupWindow") ||
                list is ListView
            if (validWidth && anchorInTopBar && looksLikeWeChatDropDown) {
                return true
            }
        }
        return false
    }

    private fun stylePopupMenu(
        popup: PopupWindow,
        content: View,
        act: Activity,
        session: ThemeSession
    ) {
        val hostDecor = act.window?.decorView
        val dp = content.resources.displayMetrics.density
        val cornerPx = 16f * dp

        // 1. 清除 PopupWindow 自身深灰（带顶部尖角）背景，并清掉 PopupDecorView / PopupBackgroundView 壳子背景
        runCatching { popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) }
        clearPopupWindowChrome(content)

        // 2. 找到菜单列表及其包裹容器，应用与底栏一致的毛玻璃卡片背景 + 圆角裁剪 + 柔和阴影
        val list = findMenuList(content) ?: return
        val cardTarget = pickGlassCardContainer(content, list)

        // 若外层容器曾带有顶部深灰小尖角 ImageView，隐藏掉避免破坏毛玻璃整体感
        hideTopTriangleArrows(content, list, dp)

        // 清理卡片外部残留背景与默认方框阴影，确保仅由 16dp 圆角毛玻璃卡片投射柔和阴影
        var p = cardTarget.parent as? View
        while (p != null) {
            if (p.background != null && !ListSurfaceHelper.isOurDrawable(p.background)) {
                p.background = ColorDrawable(Color.TRANSPARENT)
            }
            if (p.elevation > 0f) {
                p.elevation = 0f
            }
            p = p.parent as? View
        }

        // 标记为独立毛玻璃浮层，防止 HomePagesModule.obtainView 把毛玻璃背景冲刷成透明哨兵
        cardTarget.setTag(Tags.FLOATING_BAR, true)
        list.setTag(Tags.FLOATING_BAR, true)

        // 在主体容器上挂 FloatingGlassPopupDrawable
        val existingGlass = cardTarget.background as? FloatingGlassPopupDrawable
        if (existingGlass != null) {
            existingGlass.updateSession(session)
        } else {
            cardTarget.background = FloatingGlassPopupDrawable(session, hostDecor)
        }
        val padV = (6 * dp).toInt()
        if (cardTarget.paddingTop > (12 * dp).toInt() || cardTarget.paddingTop == 0) {
            // 微信原带尖角 .9.png 常给容器留出过大的顶部尖角 padding，统一收整为对称内边距
            cardTarget.setPadding(0, padV, 0, padV)
        }
        cardTarget.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                }
            }
        }
        cardTarget.clipToOutline = true
        cardTarget.elevation = 8f * dp
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                cardTarget.outlineAmbientShadowColor = 0x24000000
                cardTarget.outlineSpotShadowColor = 0x2E000000
            }
        }

        // 3. 列表本身清底 + 淡化分割线 + 监听子行动态挂载
        if (list !== cardTarget) {
            list.background = ColorDrawable(Color.TRANSPARENT)
        }
        if (list is AbsListView) {
            list.cacheColorHint = Color.TRANSPARENT
            list.isScrollingCacheEnabled = false
        }
        if (list is ListView) {
            val divColor = ThemeSession.withAlpha(session.dividerColor, 0x22)
            val origH = list.dividerHeight
            runCatching {
                list.divider = ColorDrawable(divColor)
                list.dividerHeight = if (origH > 0) origH.coerceAtMost((1 * dp).toInt().coerceAtLeast(1)) else 0
            }
        }

        val sessionRef = WeakReference(session)
        val actRef = WeakReference(act)
        installListRowWatcher(list, actRef, sessionRef)

        // 立即刷已有行，并在首帧 layout 后再补刷一次（兜底首次弹窗异步 inflate 的菜单项）
        styleAllRows(list, act, session)
        content.post {
            if (!ThemeEngine.isActive()) return@post
            val s = ThemeEngine.session ?: return@post
            clearPopupWindowChrome(content)
            hideTopTriangleArrows(content, list, dp)
            val bg = cardTarget.background
            if (bg is FloatingGlassPopupDrawable) {
                bg.updateSession(s)
            } else {
                cardTarget.background = FloatingGlassPopupDrawable(s, hostDecor)
            }
            styleAllRows(list, act, s)
            cardTarget.invalidate()
        }
    }

    private fun clearPopupWindowChrome(content: View) {
        var cur: View? = content.rootView
        if (cur != null && cur !== content) {
            if (cur.background != null && !ListSurfaceHelper.isOurDrawable(cur.background)) {
                cur.background = ColorDrawable(Color.TRANSPARENT)
            }
            if (cur is ViewGroup) {
                for (i in 0 until cur.childCount) {
                    val c = cur.getChildAt(i) ?: continue
                    if (c !== content && c.background != null && !ListSurfaceHelper.isOurDrawable(c.background)) {
                        c.background = ColorDrawable(Color.TRANSPARENT)
                    }
                }
            }
        }
    }

    private fun pickGlassCardContainer(content: View, list: ViewGroup): View {
        // 如果 content 本身就是 ListView 或只包了一层窄框，直接把毛玻璃挂在最贴合菜单本体的容器上
        if (content === list) return list
        val parent = list.parent as? ViewGroup
        if (parent != null && parent !== content && parent.childCount == 1) {
            return parent
        }
        return list
    }

    private fun hideTopTriangleArrows(root: View, list: View, dp: Float) {
        if (root !is ViewGroup || root === list) return
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i) ?: continue
            if (c === list) continue
            if (c is ImageView) {
                val maxW = (40 * dp).toInt()
                val maxH = (24 * dp).toInt()
                val lp = c.layoutParams
                val small = (c.width in 1..maxW && c.height in 1..maxH) ||
                    (lp != null && lp.height in 1..maxH)
                if (small || c.width == 0) {
                    c.visibility = View.GONE
                }
            } else if (c is ViewGroup && !isAncestorOf(c, list)) {
                hideTopTriangleArrows(c, list, dp)
            }
        }
    }

    private fun isAncestorOf(potentialAncestor: ViewGroup, target: View): Boolean {
        var p = target.parent
        while (p is View) {
            if (p === potentialAncestor) return true
            p = p.parent
        }
        return false
    }

    private fun installListRowWatcher(
        list: ViewGroup,
        actRef: WeakReference<Activity>,
        sessionRef: WeakReference<ThemeSession>
    ) {
        if (list.getTag(Tags.HIERARCHY_WATCHED) == true) return
        list.setTag(Tags.HIERARCHY_WATCHED, true)
        list.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                if (!ThemeEngine.isActive() || child == null) return
                val act = actRef.get() ?: return
                val s = ThemeEngine.session ?: sessionRef.get() ?: return
                styleMenuRow(child, act, s, depth = 0)
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }

    private fun styleAllRows(list: ViewGroup, act: Activity, session: ThemeSession) {
        if (System.currentTimeMillis() - ThemeEngine.lastDebugDumpAt < 15000L) {
            runCatching {
                val psb = StringBuilder()
                fun walk(v: View, d: Int) {
                    if (d > 10 || psb.length > 9000) return
                    val bgd = v.background
                    val src = if (v is ImageView && v.drawable != null) " src=" + v.drawable.javaClass.name else ""
                    psb.append("  ".repeat(d)).append(v.javaClass.name)
                        .append('[').append(v.width).append('x').append(v.height).append("]/").append(bgd?.javaClass?.name ?: "-").append(src)
                    if (v.visibility != View.VISIBLE) psb.append(" vis=").append(v.visibility)
                    if (v is TextView) {
                        psb.append(" tc=#").append(Integer.toHexString(v.currentTextColor))
                        if (!v.text.isNullOrBlank()) psb.append("=\"").append(v.text.take(12)).append('"')
                    }
                    val desc = v.contentDescription
                    if (!desc.isNullOrBlank()) psb.append(" desc=\"").append(desc.take(12)).append('"')
                    psb.append('\n')
                    if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i) ?: continue, d + 1)
                }
                walk(list, 0)
                val pt = psb.toString()
                var p = 0
                while (p < pt.length) {
                    val e = (p + 3000).coerceAtMost(pt.length)
                    Log.i(TAG, "POPUP_TREE[${p / 3000 + 1}]:\n" + pt.substring(p, e))
                    p = e
                }
            }
        }
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) ?: continue
            styleMenuRow(row, act, session, depth = 0)
        }
    }

    private fun styleMenuRow(v: View, act: Activity, session: ThemeSession, depth: Int) {
        if (depth > 8) return
        val dp = v.resources.displayMetrics.density
        // 行级：主题包提供菜单图标资产时，按行文案语义替换左侧图标
        if (depth == 0 && v is ViewGroup) {
            runCatching { applyMenuAssetIcon(v, session) }
        }

        if (v is TextView) {
            // 保护红点数字角标（1~3 位数字带红底），其余菜单文字统一用主题主文字色
            val txt = v.text?.toString()?.trim().orEmpty()
            val isBadge = txt.isNotEmpty() && txt.length <= 3 && txt.all { it.isDigit() || it == '+' }
            if (!isBadge) {
                v.setTextColor(session.textPrimary)
                if (v.background != null && ListSurfaceHelper.isNeutralDrawable(v.background, allowComplex = true)) {
                    v.background = ColorDrawable(Color.TRANSPARENT)
                }
            }
            return
        }

        if (v is ImageView) {
            // 已换成主题资产图标的项：不再参与原生 glyph 的 tint 着色
            if (v.drawable is AssetIconDrawable) return
            // 跳过极小红点提示（<= 12dp），将菜单单色白图标染为深色（浅色主题下清晰可见）
            val lp = v.layoutParams
            val w = v.width.takeIf { it > 0 } ?: (lp?.width ?: 0)
            val h = v.height.takeIf { it > 0 } ?: (lp?.height ?: 0)
            val isTinyDot = (w in 1..(12 * dp).toInt() && h in 1..(12 * dp).toInt())
            if (!isTinyDot && session.isLightTheme) {
                tintMenuIcon(v, session.textPrimary)
            }
            return
        }

        if (v is ViewGroup) {
            if (v.background != null && !ListSurfaceHelper.isOurDrawable(v.background)) {
                v.background = ColorDrawable(Color.TRANSPARENT)
            }
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                styleMenuRow(c, act, session, depth + 1)
            }
        } else {
            // 行内 1~2dp 深灰分割线改淡为极浅细线
            val h = v.height.takeIf { it > 0 } ?: (v.layoutParams?.height ?: 0)
            if (h in 1..(3 * dp).toInt()) {
                v.background = ColorDrawable(ThemeSession.withAlpha(session.dividerColor, 0x22))
            } else if (v.background != null && ListSurfaceHelper.isNeutralDrawable(v.background, allowComplex = true)) {
                v.background = ColorDrawable(Color.TRANSPARENT)
            }
        }
    }

    /** 首页右上角「+」菜单：按行文案找到规范 key，用主题包 `assets.menu.icons` 位图替换图标。 */
    private fun applyMenuAssetIcon(row: ViewGroup, session: ThemeSession) {
        if (session.menuIcons.isEmpty()) return
        val label = findRowLabel(row, 0) ?: return
        val key = IconKeys.menuKeyForLabel(label) ?: return
        val bmp = session.menuIcons[key] ?: return
        val iv = findRowIconView(row, 0) ?: return
        val sk = session.styleKey + ":menu:" + key
        val cur = iv.drawable
        if (cur is AssetIconDrawable && cur.styleKey == sk && cur.key == key) return
        iv.imageTintList = null
        iv.colorFilter = null
        iv.setImageDrawable(AssetIconDrawable(bmp, key, sk))
    }

    private fun findRowLabel(v: View, depth: Int): String? {
        if (depth > 6) return null
        if (v is TextView) {
            val t = v.text?.toString()?.trim()
            if (!t.isNullOrEmpty() && t.length <= 10) return t
            return null
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val r = findRowLabel(v.getChildAt(i) ?: continue, depth + 1)
                if (r != null) return r
            }
        }
        return null
    }

    private fun findRowIconView(v: View, depth: Int): ImageView? {
        if (depth > 5) return null
        if (v is ImageView) {
            val lp = v.layoutParams
            val w = v.width.takeIf { it > 0 } ?: (lp?.width ?: 0)
            val h = v.height.takeIf { it > 0 } ?: (lp?.height ?: 0)
            if (w in 40..160 && h in 40..160) return v
            return null
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val r = findRowIconView(v.getChildAt(i) ?: continue, depth + 1)
                if (r != null) return r
            }
        }
        return null
    }

    private fun tintMenuIcon(iv: ImageView, tintColor: Int) {
        // 微信 WeImageView 内部维护 mIconColor，优先调 setIconColor 再补标准 ColorFilter，双重防回弹
        runCatching {
            val m = iv.javaClass.getMethod("setIconColor", Int::class.javaPrimitiveType)
            m.invoke(iv, tintColor)
        }
        runCatching {
            iv.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        }
    }

    private fun findMenuList(v: View, depth: Int = 0): ViewGroup? {
        if (depth > 8) return null
        if (v is AbsListView) return v
        if (v is ViewGroup) {
            val n = v.javaClass.name
            if (n.endsWith(".RecyclerView") || n.endsWith(".WxRecyclerView")) return v
            for (i in 0 until v.childCount) {
                val found = findMenuList(v.getChildAt(i) ?: continue, depth + 1)
                if (found != null) return found
            }
        }
        return null
    }

    private fun containsPlusMenuText(v: View, depth: Int = 0): Boolean {
        if (depth > 8) return false
        if (v is TextView) {
            val t = v.text?.toString() ?: return false
            for (kw in PLUS_MENU_KEYWORDS) {
                if (t.contains(kw)) return true
            }
            return false
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (containsPlusMenuText(v.getChildAt(i) ?: continue, depth + 1)) return true
            }
        }
        return false
    }
}
