package com.yutheme.core

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.yutheme.theme.ThemeSession

/**
 * 列表行 → 玻璃卡片。只处理注册过的列表（RecyclerView / ListView / 我页的纵向 LinearLayout 块）的
 * 直接子项；事件驱动（attach / onLayout / 页面刷新），不做全页每帧扫描。
 */
object RowStyler {
    const val ROLE_NONE = 0
    const val ROLE_ROWS = 1

    private const val KIND_CARD = 1
    private const val KIND_SKIP = 2
    private const val KIND_HINT = 3

    private data class RowState(
        val kind: Int,
        val hasMargins: Boolean,
        val left: Int,
        val right: Int,
        val bottom: Int
    )

    fun registerList(list: ViewGroup, rows: Boolean) {
        list.setTag(Tags.LIST_ROLE, if (rows) ROLE_ROWS else ROLE_NONE)
    }

    fun onViewAttached(view: View) {
        if (!ThemeEngine.isActive()) return
        var child: View = view
        var parent = view.parent as? View
        var depth = 0
        while (parent != null && depth < 10) {
            val role = parent.getTag(Tags.LIST_ROLE) as? Int
            if (role != null) {
                if (role == ROLE_ROWS) styleRow(child)
                return
            }
            child = parent
            parent = parent.parent as? View
            depth++
        }
    }

    fun onListLayout(list: ViewGroup) {
        val role = list.getTag(Tags.LIST_ROLE) as? Int ?: return
        if (role != ROLE_ROWS) return
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            styleRow(child)
        }
    }

    fun styleListChildren(list: ViewGroup) {
        val role = list.getTag(Tags.LIST_ROLE) as? Int ?: return
        if (role != ROLE_ROWS) return
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            styleRow(child)
        }
    }

    /** 对单个行视图套卡片 / 跳过 / 提示行透明；可重复调用（幂等）。 */
    fun styleRow(row: View, forceAll: Boolean = true) {
        val session = ThemeEngine.session ?: return
        if (!row.isAttachedToWindow && row.parent == null) return
        val name = row.javaClass.name
        // 任务栏 / 小程序下拉浮层 / 桌面容器：不是列表行
        if (name.contains("TaskBar") || name.contains("AppBrand") || name.contains("Desktop") || name.contains("WeApp")) {
            return
        }
        val state = row.getTag(Tags.ROW_STATE) as? RowState
        val w = row.width
        val h = row.height
        val measured = w > 0 && h > 0

        // 高度过大的容器（ListView 头部的联系人群组、我页资料头）：不当卡片，但要把里面的行/白块处理掉
        if (measured && h > session.rowMaxHeightPx) {
            restoreRow(row, session, state)
            handleLargeContainer(row, session, 0)
            return
        }
        // 过小的分隔条：跳过，恢复原样
        if (measured && h < 24f * session.density) {
            restoreRow(row, session, state)
            return
        }
        if (w > 0 && h == 0) {
            restoreRow(row, session, state)
            return
        }
        if (measured && !hasVisibleContent(row, 0)) {
            restoreRow(row, session, state)
            return
        }
        if (measured && isWindowsHint(row, 0)) {
            applyHint(row, state)
            return
        }
        if (isMeChips(row)) {
            // 胶囊行：保留胶囊本身，只清掉整行白底（不套卡）
            row.setTag(Tags.ROW_STATE, null)
            row.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
            if (row.background != null) row.background = null
            clearWideBackdrop(row as? ViewGroup, row.width, row.height, 0)
            return
        }
        // 我页头像资料头（含「微信号：」）：不套玻璃卡，头像/文字直接浮在壁纸上
        if (measured && containsText(row, 0) { it.contains("微信号") }) {
            row.setTag(Tags.ROW_STATE, RowState(KIND_SKIP, false, 0, 0, 0))
            if (row.getTag(Tags.POLICY) is Int) row.setTag(Tags.POLICY, null)
            if (row.background is GlassCardDrawable) row.background = null
            if (row.background != null && row.background !is WallpaperDrawable) row.background = null
            return
        }

        // ── 分组 item（设置页等：「账号」等分组标题 + 一条内容行被包在同一个 RecyclerView item 里）──
        // 不能给整个 item 套卡（会把标题也圈进大框、并与内容行的小卡重叠）。改为：清掉 item 自己背景，
        // 只把里面的内容行当普通行套卡；分组标题文字直接浮在壁纸上。
        if (measured && row is ViewGroup) {
            val inner = pickGroupInnerRow(row, session)
            if (inner != null) {
                if (state?.kind != KIND_SKIP) row.setTag(Tags.ROW_STATE, RowState(KIND_SKIP, false, 0, 0, 0))
                row.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                if (row.background != null) row.background = null
                styleRow(inner)
                return
            }
        }

        // ── 玻璃卡片（留白由 GlassCardDrawable 内缩绘制，不动 layoutParams） ──
        if (state?.kind != KIND_CARD) row.setTag(Tags.ROW_STATE, RowState(KIND_CARD, false, 0, 0, 0))
        if ((row.getTag(Tags.POLICY) as? Int) != ViewHooks.POLICY_CARD) {
            row.setTag(Tags.POLICY, ViewHooks.POLICY_CARD)
        }
        val cur = row.background
        if (cur !is GlassCardDrawable || cur.styleKey != session.styleKey + ":card") {
            row.background = GlassCardDrawable(session)
        }
        if (measured) stripInnerFills(row as? ViewGroup, row.width, row.height, session, 0)
    }

    /**
     * 分组 item 检测：item 自身较高（含分组标题），但内部有一个「全宽、行高」的子容器。
     * 典型：设置页的「账号」+「个人资料」共用一个 RecyclerView item。
     */
    private fun pickGroupInnerRow(row: ViewGroup, session: ThemeSession): ViewGroup? {
        val rowW = row.width
        val rowH = row.height
        if (rowW <= 0 || rowH < 24f * session.density) return null
        var best: ViewGroup? = null
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i) as? ViewGroup ?: continue
            if (!c.isShown) continue
            val cw = c.width
            val ch = c.height
            if (cw < rowW * 0.9f) continue
            if (ch < 24f * session.density || ch > session.rowMaxHeightPx) continue
            // 找高度最大的那个全宽行容器
            if (best == null || ch > best.height) best = c
        }
        val inner = best ?: return null
        // item 高度比内容行高 → 说明上面还有分组标题/说明文字（设置页：组标题 94px + 行 151px = 245px）
        return if (rowH - inner.height >= (20f * session.density).toInt()) inner else null
    }

    private fun restoreRow(row: View, session: ThemeSession, state: RowState?) {
        if (state == null) return
        if (row.getTag(Tags.POLICY) is Int) row.setTag(Tags.POLICY, null)
        if (row.background is GlassCardDrawable) row.background = null
        row.setTag(Tags.ROW_STATE, RowState(KIND_SKIP, false, 0, 0, 0))
    }

    /** 「已登录 Windows 电脑」提示行：全透明、无气泡、清掉内部底板。 */
    private fun applyHint(row: View, state: RowState?) {
        if (state?.kind != KIND_HINT) {
            row.setTag(Tags.ROW_STATE, RowState(KIND_HINT, false, 0, 0, 0))
        }
        row.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
        if (row.background != null) row.background = null
        val lp = row.layoutParams
        if (lp is ViewGroup.MarginLayoutParams) {
            if (lp.leftMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != 0) {
                lp.leftMargin = 0
                lp.rightMargin = 0
                lp.bottomMargin = 0
                row.layoutParams = lp
            }
        }
        clearSubtree(row as? ViewGroup, 0, 4)
    }

    /** 列表里的大容器（header）：清掉大的白色块；里面像行的子块照常套卡/识别胶囊行。 */
    private fun handleLargeContainer(v: View, session: ThemeSession, depth: Int) {
        if (depth > 3 || v !is ViewGroup) return
        val rootW = v.rootView.width.takeIf { it > 0 } ?: v.width
        if (rootW <= 0) return
        for (i in 0 until v.childCount) {
            val child = v.getChildAt(i) ?: continue
            if (!child.isShown) continue
            val cw = child.width
            val ch = child.height
            if (cw <= 0 || ch <= 0) continue
            val name = child.javaClass.name
            if (name.contains("TaskBar") || name.contains("AppBrand") || name.contains("WeApp")) continue
            val huge = ch > session.rowMaxHeightPx
            val rowLike = child is ViewGroup && cw >= rootW * 0.72f && ch >= 24f * session.density && ch <= session.rowMaxHeightPx
            if (rowLike) {
                styleRow(child)
                continue
            }
            if (cw >= rootW * 0.5f && (huge || child is ImageView)) {
                val bg = child.background
                if (bg != null && bg !is GlassCardDrawable && bg !is GlassBarDrawable &&
                    bg !is BubbleDrawable && bg !is WallpaperDrawable
                ) {
                    child.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                    child.background = null
                    if (Build.VERSION.SDK_INT >= 23 && child.foreground != null) child.foreground = null
                }
            }
            if (child is ViewGroup && huge) handleLargeContainer(child, session, depth + 1)
        }
    }

    /** 胶囊行内部的整行白底容器（如 LinearLayout 840x130 / ColorDrawable #ffffffff）：清掉，露出壁纸。 */
    private fun clearWideBackdrop(group: ViewGroup?, rowW: Int, rowH: Int, depth: Int) {
        group ?: return
        if (depth > 2 || rowW <= 0 || rowH <= 0) return
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i) ?: continue
            if (!c.isShown) continue
            val bg = c.background
            if (bg != null && bg !is GlassCardDrawable && bg !is GlassBarDrawable && bg !is BubbleDrawable) {
                if (c.width * 10 >= rowW * 7 && c.height * 10 >= rowH * 6) {
                    c.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                    c.background = null
                }
            }
            if (c is ViewGroup) clearWideBackdrop(c, rowW, rowH, depth + 1)
        }
    }

    private fun clearSubtree(group: ViewGroup?, depth: Int, maxDepth: Int) {
        group ?: return
        if (depth > maxDepth) return
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i) ?: continue
            if (!c.isShown) continue
            if (c.background != null) {
                c.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                c.background = null
            }
            if (c is ViewGroup) clearSubtree(c, depth + 1, maxDepth)
        }
    }

    private fun stripInnerFills(group: ViewGroup?, rowW: Int, rowH: Int, session: ThemeSession, depth: Int) {
        group ?: return
        if (depth > 5 || rowW <= 0 || rowH <= 0) return
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i) ?: continue
            if (!c.isShown) continue
            if (c.getTag(Tags.SKIP) != null) continue
            val cw = c.width
            val ch = c.height
            val d = c.background
            if (d != null && d !is GlassCardDrawable && d !is BubbleDrawable && d !is WallpaperDrawable &&
                cw > 0 && ch > 0 && cw * 10 >= rowW * 5 && ch * 100 >= rowH * 30
            ) {
                c.setTag(Tags.POLICY, ViewHooks.POLICY_CLEAR)
                c.background = null
            }
            if (Build.VERSION.SDK_INT >= 23) {
                val fg = c.foreground
                if (fg != null && cw * 10 >= rowW * 5 && ch * 100 >= rowH * 30) {
                    c.foreground = null
                }
            }
            if (c is ViewGroup) stripInnerFills(c, rowW, rowH, session, depth + 1)
        }
    }

    private fun hasVisibleContent(v: View, depth: Int): Boolean {
        if (depth > 6) return false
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
                if (hasVisibleContent(c, depth + 1)) return true
            }
        }
        return false
    }

    private fun isWindowsHint(v: View, depth: Int): Boolean {
        if (depth > 5) return false
        if (v is TextView) {
            val t = v.text?.toString() ?: ""
            if (t.contains("已登录") && (t.contains("Windows") || t.contains("电脑"))) return true
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (!c.isShown) continue
                if (isWindowsHint(c, depth + 1)) return true
            }
        }
        return false
    }

    /** 「我」页顶部 +状态 / 等N个朋友 胶囊行：原样保留，不套卡、不改 margin。 */
    private fun isMeChips(v: View): Boolean {
        if (v.width > 0 && v.width >= v.rootView.width * 0.95f) return false
        return containsText(v, 0) { t ->
            t.contains("个朋友") || (t.contains("状态") && (t.contains("+") || t.contains("＋")))
        }
    }

    private fun containsText(v: View, depth: Int, pred: (String) -> Boolean): Boolean {
        if (depth > 4) return false
        if (v is TextView) {
            val t = v.text?.toString() ?: ""
            if (t.isNotEmpty() && pred(t)) return true
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (containsText(c, depth + 1, pred)) return true
            }
        }
        return false
    }
}
