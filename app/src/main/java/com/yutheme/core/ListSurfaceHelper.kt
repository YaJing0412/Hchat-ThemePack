package com.yutheme.core

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.ColorStateListDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.NinePatchDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import java.lang.reflect.Field
import kotlin.math.max
import kotlin.math.min

/**
 * 列表与中性底板全类型净化工具（对标 DXWeChat 的 isNeutralDrawable + isNeutralColor）。
 *
 * 关键修复：
 *  1. 不再只清浅色（lum > 0.78），而是清理所有黑白灰中性底板（chroma <= 26, alpha >= 20），
 *     彻底根治深色模式或深色容器留下整块黑底板导致「部分页面黑屏看不清字」。
 *  2. 完整识别 ColorDrawable / ColorStateListDrawable / ShapeDrawable / GradientDrawable /
 *     DrawableWrapper / StateListDrawable / LayerDrawable / RippleDrawable / NinePatchDrawable /
 *     Kinda MMKViewBackgroundBorderDrawable，告别「透明只生效一半」。
 *  3. 对话气泡、彩色按钮/红点/角标、头像图片与下拉小程序暗色面板依然严格保护。
 */
object ListSurfaceHelper {

    private val cacheColorHintField: Field? by lazy {
        runCatching {
            AbsListView::class.java.getDeclaredField("mCacheColorHint").apply {
                isAccessible = true
            }
        }.getOrNull()
    }

    @Volatile
    private var kindaBgColorField: Field? = null

    @Volatile
    private var kindaInsetDrawableField: Field? = null

    @Volatile
    private var kindaBtnColorField: Field? = null

    fun isScrollableList(v: View): Boolean {
        if (v is AbsListView) return true
        val n = v.javaClass.name
        return n.endsWith(".RecyclerView") ||
            n.endsWith(".WxRecyclerView") ||
            n.endsWith(".ConversationListView") ||
            n.endsWith(".ConversationRecyclerView") ||
            n.endsWith(".GradientBackgroundRecyclerView") ||
            n.endsWith(".PullDownListView") ||
            n.endsWith(".PinnedHeaderListView")
    }

    fun isConversationListName(clsName: String): Boolean =
        clsName.endsWith(".ConversationListView") || clsName.endsWith(".ConversationRecyclerView")

    fun isPureBackdropOverlay(clsName: String): Boolean =
        clsName.endsWith(".DynamicBgContainer") ||
            clsName.endsWith(".GradientColorBackgroundView") ||
            clsName.endsWith(".DynamicBackgroundGLSurfaceView") ||
            clsName.endsWith(".DynamicBgGLSurfaceView") ||
            clsName.endsWith(".StoryMuteView") ||
            clsName.endsWith(".TaskBarBottomView")

    /** 清理 AbsListView / ListView 的背景、滚动缓存色、Canvas Paint 与中性粗分割线。 */
    fun cleanAbsListView(list: AbsListView, activity: Activity?) {
        if (list.getTag(Tags.FLOATING_BAR) == true || list.background is FloatingGlassPopupDrawable) return
        ViewStateBackup.setSentinelBg(list, Color.TRANSPARENT, activity)
        val clsName = list.javaClass.name
        if (isConversationListName(clsName)) {
            ViewStateBackup.neutralizeCanvasScrimPaints(list, activity)
        }
        if (list.getTag(Tags.LIST_CLEANED) != true) {
            list.setTag(Tags.LIST_CLEANED, true)
            runCatching {
                list.cacheColorHint = Color.TRANSPARENT
                list.isScrollingCacheEnabled = false
                @Suppress("DEPRECATION")
                list.isDrawingCacheEnabled = false
                val f = cacheColorHintField
                if (f != null && f.getInt(list) != 0) {
                    f.setInt(list, 0)
                }
            }
        }
        if (list is ListView) {
            val dp = list.resources.displayMetrics.density
            val div = list.divider
            if (div != null && div !is TransparentSentinelDrawable &&
                (isConversationListName(clsName) ||
                    (list.dividerHeight > (2 * dp).toInt() && isNeutralDrawable(div, allowComplex = true)))
            ) {
                ViewStateBackup.setTransparentDivider(list, activity)
            }
        }
    }

    /** 净化单条列表行（消息/通讯录/发现/我/设置/二级页列表项）：纯透明浮壁纸。 */
    fun sanitizeRow(
        row: View,
        activity: Activity?,
        decor: ViewGroup? = null,
        maxDepth: Int = 10,
        guardBannerDepth: Boolean = false
    ) {
        if (isProtectedSubtree(row)) return
        val dp = row.resources.displayMetrics.density
        sanitizeRowNode(row, activity, decor, dp, depth = 0, maxDepth = maxDepth, guardBannerDepth = guardBannerDepth)
    }

    private fun sanitizeRowNode(
        v: View,
        activity: Activity?,
        decor: ViewGroup?,
        dp: Float,
        depth: Int,
        maxDepth: Int,
        guardBannerDepth: Boolean
    ) {
        if (depth > maxDepth || isProtectedSubtree(v)) return
        val clsName = v.javaClass.name

        // 隐藏行内杂项遮罩层
        if (isPureBackdropOverlay(clsName)) {
            ViewStateBackup.hideBackdropView(v, activity)
            GuardRegistry.register(decor, v, GuardRegistry.KIND_HIDDEN)
            return
        }

        // 保护头像/图标 ImageView，但清理无图的巨型全宽占位底板 ImageView（如「我」页头部白底/渐变底板）
        if (v is ImageView) {
            val lp = v.layoutParams
            val wideEnough = v.width >= (220 * dp).toInt() ||
                (v.width == 0 && lp?.width == ViewGroup.LayoutParams.MATCH_PARENT)
            val tallEnough = v.height >= (36 * dp).toInt() ||
                (v.height == 0 && lp != null && (lp.height == ViewGroup.LayoutParams.MATCH_PARENT || lp.height >= (36 * dp).toInt()))
            if (v.drawable == null && wideEnough && tallEnough &&
                isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            }
            return
        }
        if (v is EditText || v is Button || v is CompoundButton) return

        if (v is TextView) {
            val lp = v.layoutParams
            val isMatchWidth = v.width == 0 && lp?.width == ViewGroup.LayoutParams.MATCH_PARENT
            // 1) 空文案的宽占位 TextView（如「我」页/发现页 22px 灰白间隔条）
            // 2) 全宽中性底板 TextView（如通讯录 A/B/C 分组标题条；角标/徽章窄且彩色，绝不误伤）
            val isEmptySpacer = v.text.isNullOrEmpty() && (v.width > (100 * dp).toInt() || isMatchWidth)
            val isFullWidthSectionHeader = v.width >= (240 * dp).toInt() || isMatchWidth
            if ((isEmptySpacer || isFullWidthSectionHeader) &&
                isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            }
            return
        }

        if (v is ViewGroup) {
            val bg = v.background
            val lp = v.layoutParams
            val wideEnough = v.width == 0 ||
                v.width >= (120 * dp).toInt() ||
                lp?.width == ViewGroup.LayoutParams.MATCH_PARENT
            if (bg != null && !isOurDrawable(bg)) {
                if (wideEnough && isNeutralDrawable(bg, allowComplex = depth <= 8)) {
                    ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                    // 行根与前两层（会话顶部横幅扩至前 4 层）登记防回弹，杜绝「已登录Windows电脑」等横幅异步刷白
                    if (depth <= 2 || (guardBannerDepth && depth <= 4) || clsName.contains("Conversation")) {
                        GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
                    }
                }
            } else if (bg == null && (
                    (depth <= 2 && clsName.contains("Conversation")) ||
                        (guardBannerDepth && depth <= 3 && wideEnough)
                    )
            ) {
                // 会话顶部占位 Header（如初始 1080x0 GONE 的电脑登录条）提前挂哨兵并登记防回弹
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
                GuardRegistry.register(decor, v, GuardRegistry.KIND_TRANSPARENT)
            }
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                sanitizeRowNode(c, activity, decor, dp, depth + 1, maxDepth, guardBannerDepth)
            }
        } else {
            // 非 ViewGroup 空白占位块（如设置项间 12dp 灰黑间隔条 View；排除 1~2px 细分割线）
            val lp = v.layoutParams
            val wideEnough = v.width > (120 * dp).toInt() ||
                (v.width == 0 && lp?.width == ViewGroup.LayoutParams.MATCH_PARENT)
            val tallEnough = v.height > (3 * dp).toInt() ||
                (v.height == 0 && lp != null && lp.height > (3 * dp).toInt())
            if (wideEnough && tallEnough &&
                isNeutralDrawable(v.background, allowComplex = true)
            ) {
                ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            }
        }
    }

    /** 清理结构容器的中性底板（黑白灰全通吃）。 */
    fun sanitizeContainerBg(
        v: View,
        activity: Activity?,
        allowComplex: Boolean,
        minWidthDp: Float = 160f
    ): Boolean {
        val bg = v.background ?: return false
        if (isOurDrawable(bg)) return false
        val dp = v.resources.displayMetrics.density
        val wideEnough = v.width == 0 || v.width >= (minWidthDp * dp).toInt()
        if (!wideEnough) return false
        if (isNeutralDrawable(bg, allowComplex)) {
            ViewStateBackup.setSentinelBg(v, Color.TRANSPARENT, activity)
            return true
        }
        return false
    }

    fun isOurDrawable(d: Drawable?): Boolean {
        return d is TransparentSentinelDrawable ||
            d is WallpaperDrawable ||
            d is TopBarWallpaperDrawable ||
            d is FloatingCapsuleDrawable ||
            d is FloatingGlassPopupDrawable ||
            d is InputOutlineDrawable
    }

    /** 跳过深色下拉小程序面板、悬浮底栏自身、壁纸层、聊天气泡与输入栏本体。 */
    fun isProtectedSubtree(v: View): Boolean {
        if (v.getTag(Tags.FLOATING_BAR) == true || v.getTag(Tags.BACKGROUND_VIEW) == true) return true
        val n = v.javaClass.name
        return n.contains("TaskBarContainer") ||
            n.contains("TaskBarView") ||
            n.contains("AppBrand") ||
            n.contains("WeApp") ||
            n.contains("ChatFooter") ||
            n.contains("BubbleCornorLayout") ||
            n.contains("ChattingItem")
    }

    /** 判断 Drawable 是否为黑白灰中性底板（覆盖 Android 10~16 微信全部常见 Drawable 类型）。 */
    fun isNeutralDrawable(bg: Drawable?, allowComplex: Boolean): Boolean {
        if (bg == null || isOurDrawable(bg) || bg is BitmapDrawable) return false

        if (bg is ColorDrawable) {
            return isNeutralColor(bg.color)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && bg is ColorStateListDrawable) {
            return isNeutralColor(bg.colorStateList.defaultColor)
        }
        if (bg is ShapeDrawable) {
            return isNeutralColor(bg.paint.color)
        }
        if (bg is GradientDrawable) {
            val c = extractGradientColor(bg)
            if (c != null) return isNeutralColor(c)
            return allowComplex
        }
        if (bg is DrawableWrapper) {
            val inner = bg.drawable
            if (inner != null && inner !== bg) {
                return isNeutralDrawable(inner, allowComplex)
            }
        }
        if (bg is StateListDrawable) {
            val cur = runCatching { bg.current }.getOrNull()
            if (cur != null && cur !== bg) {
                return isNeutralDrawable(cur, allowComplex)
            }
            return allowComplex
        }
        if (bg is LayerDrawable) {
            if (bg.numberOfLayers > 0) {
                val base = bg.getDrawable(0)
                if (base != null && base !== bg) {
                    return isNeutralDrawable(base, allowComplex)
                }
            }
            return allowComplex
        }
        if (bg is RippleDrawable) {
            return allowComplex
        }
        if (bg is NinePatchDrawable) {
            return allowComplex
        }

        val bgName = bg.javaClass.name
        if (bgName == "com.tencent.kinda.framework.widget.base.MMKViewBackgroundBorderDrawable") {
            return isNeutralKindaBorderDrawable(bg, allowComplex)
        }
        if (bgName == "com.tencent.kinda.framework.widget.base.MMKButton\$BackgroundColorDrawable") {
            return isNeutralKindaBtnDrawable(bg)
        }
        return false
    }

    private fun extractGradientColor(gd: GradientDrawable): Int? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            gd.color?.let { return it.defaultColor }
            gd.colors?.firstOrNull()?.let { return it }
        }
        return null
    }

    private fun isNeutralKindaBorderDrawable(bg: Drawable, allowComplex: Boolean): Boolean {
        return runCatching {
            val fColor = kindaBgColorField ?: bg.javaClass.getDeclaredField("backgroundColor").apply {
                isAccessible = true
            }.also { kindaBgColorField = it }
            val c = fColor.getInt(bg)
            if (Color.alpha(c) >= 20) {
                isNeutralColor(c)
            } else {
                val fInset = kindaInsetDrawableField ?: bg.javaClass.getDeclaredField("insetDrawable").apply {
                    isAccessible = true
                }.also { kindaInsetDrawableField = it }
                val inset = fInset.get(bg) as? Drawable
                inset != null && isNeutralDrawable(inset, allowComplex)
            }
        }.getOrDefault(false)
    }

    private fun isNeutralKindaBtnDrawable(bg: Drawable): Boolean {
        return runCatching {
            val fColor = kindaBtnColorField ?: bg.javaClass.getDeclaredField("color").apply {
                isAccessible = true
            }.also { kindaBtnColorField = it }
            isNeutralColor(fColor.getInt(bg))
        }.getOrDefault(false)
    }

    /**
     * 黑白灰全中性色判据（对标 DXWeChat）：
     * alpha >= 20 且色度 chroma <= 26（不管亮白 #FFFFFF、浅灰 #EDEDED 还是暗黑 #111111/#191919），
     * 彩色（绿按钮、红角标、蓝链接、橙提示条）因 chroma > 26 全数保留！
     */
    fun isNeutralColor(color: Int): Boolean {
        val a = Color.alpha(color)
        if (a < 20) return false
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        return chroma <= 26
    }
}
