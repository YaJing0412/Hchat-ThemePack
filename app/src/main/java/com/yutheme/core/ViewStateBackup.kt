package com.yutheme.core

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.ListView
import android.widget.TextView
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/**
 * 微信原生 View 状态备份与还原器（精准 Dirty-Flag 模式）。
 *
 * 严格遵循「只还原真正被主题修改过的属性」原则：
 *  - 改背景只备份/还原 background，绝不倒带微信正常业务变化过的 visibility/alpha；
 *  - 改文字颜色只备份/还原 textColors；
 *  - 隐藏遮罩或原生底栏才备份/还原 alpha/visibility/scale/accessibility。
 */
object ViewStateBackup {

    private class Snapshot {
        var bgDirty: Boolean = false
        var background: Drawable? = null

        var alphaDirty: Boolean = false
        var alpha: Float = 1f

        var visibilityDirty: Boolean = false
        var visibility: Int = View.VISIBLE

        var scaleDirty: Boolean = false
        var scaleX: Float = 1f
        var scaleY: Float = 1f

        var accessibilityDirty: Boolean = false
        var importantForAccessibility: Int = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

        var textColorsDirty: Boolean = false
        var textColors: ColorStateList? = null

        var actionBarPrimaryDirty: Boolean = false
        var actionBarPrimary: Drawable? = null

        var neatColorDirty: Boolean = false
        var neatOrigColor: Int = 0

        var paddingDirty: Boolean = false
        var paddingRelative: Boolean = false
        var padStart: Int = 0
        var padTop: Int = 0
        var padEnd: Int = 0
        var padBottom: Int = 0
        var padLeft: Int = 0
        var padRight: Int = 0

        var colorFilterDirty: Boolean = false
        var colorFilter: android.graphics.ColorFilter? = null

        var drawableDirty: Boolean = false
        var drawableOrig: Drawable? = null
        var imgTintDirty: Boolean = false
        var imgTint: ColorStateList? = null
        var imgCfDirty: Boolean = false
        var imgCf: android.graphics.ColorFilter? = null
        var compoundTintDirty: Boolean = false
        var compoundTint: ColorStateList? = null
        var bgTintDirty: Boolean = false
        var bgTint: ColorStateList? = null
    }

    private class WindowSnapshot(
        val windowBackground: Drawable?,
        val statusBarColor: Int,
        val navigationBarColor: Int,
        val navigationBarContrastEnforced: Boolean?,
        val statusBarContrastEnforced: Boolean?
    )

    private val trackedViews = WeakHashMap<Activity, MutableSet<View>>()
    private val windowSnapshots = WeakHashMap<Activity, WindowSnapshot>()

    /** 记录窗口级原始状态（仅首次调用生效）。 */
    fun captureWindow(activity: Activity) {
        if (windowSnapshots.containsKey(activity)) return
        val window = activity.window ?: return
        val navContrast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { window.isNavigationBarContrastEnforced }.getOrNull()
        } else null
        val statusContrast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { window.isStatusBarContrastEnforced }.getOrNull()
        } else null
        @Suppress("DEPRECATION")
        windowSnapshots[activity] = WindowSnapshot(
            windowBackground = window.decorView.background,
            statusBarColor = window.statusBarColor,
            navigationBarColor = window.navigationBarColor,
            navigationBarContrastEnforced = navContrast,
            statusBarContrastEnforced = statusContrast
        )
    }

    private fun getOrCreateSnapshot(view: View, activity: Activity?): Snapshot {
        val existing = view.getTag(Tags.STATE_BACKUP) as? Snapshot
        val snap = existing ?: Snapshot().also { view.setTag(Tags.STATE_BACKUP, it) }
        if (activity != null) {
            val set = trackedViews.getOrPut(activity) {
                Collections.newSetFromMap(WeakHashMap())
            }
            set.add(view)
        }
        return snap
    }

    /** 仅挂入还原跟踪集合（不标记任何属性为 dirty）。 */
    fun capture(view: View, activity: Activity? = findActivity(view.context)) {
        getOrCreateSnapshot(view, activity)
    }

    /** 备份背景（仅首次记录）。 */
    fun captureBg(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.bgDirty) {
            snap.bgDirty = true
            snap.background = view.background
        }
    }

    /** 备份 padding（仅首次记录；气泡等需要按主题调整内边距的控件用）。 */
    fun capturePadding(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.paddingDirty) {
            snap.paddingDirty = true
            snap.paddingRelative = view.isPaddingRelative
            snap.padStart = view.paddingStart
            snap.padTop = view.paddingTop
            snap.padEnd = view.paddingEnd
            snap.padBottom = view.paddingBottom
            snap.padLeft = view.paddingLeft
            snap.padRight = view.paddingRight
        }
    }

    /** 备份 alpha（仅首次记录）。 */
    fun captureAlpha(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.alphaDirty) {
            snap.alphaDirty = true
            snap.alpha = view.alpha
        }
    }

    /** 备份 visibility（仅首次记录）。 */
    fun captureVisibility(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.visibilityDirty) {
            snap.visibilityDirty = true
            snap.visibility = view.visibility
        }
    }

    /** 备份 scaleX/scaleY（仅首次记录）。 */
    fun captureScale(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.scaleDirty) {
            snap.scaleDirty = true
            snap.scaleX = view.scaleX
            snap.scaleY = view.scaleY
        }
    }

    /** 备份 importantForAccessibility（仅首次记录）。 */
    fun captureAccessibility(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.accessibilityDirty) {
            snap.accessibilityDirty = true
            snap.importantForAccessibility = view.importantForAccessibility
        }
    }

    /** 备份 ImageView 的 ColorFilter（加号面板图标 glyph 主题着色用；仅首次记录）。 */
    fun captureColorFilter(view: View, activity: Activity? = findActivity(view.context)) {
        if (view !is android.widget.ImageView) return
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.colorFilterDirty) {
            snap.colorFilterDirty = true
            snap.colorFilter = view.colorFilter
        }
    }

    /** 备份 ImageView 的图片 / tint / ColorFilter（页面图标替换为 AssetIconDrawable 前调用，仅首次记录）。 */
    fun captureImageView(iv: android.widget.ImageView, activity: Activity? = findActivity(iv.context)) {
        val snap = getOrCreateSnapshot(iv, activity)
        if (!snap.drawableDirty) {
            snap.drawableDirty = true
            snap.drawableOrig = iv.drawable
        }
        if (!snap.imgTintDirty) {
            snap.imgTintDirty = true
            snap.imgTint = iv.imageTintList
        }
        if (!snap.imgCfDirty) {
            snap.imgCfDirty = true
            snap.imgCf = iv.colorFilter
        }
    }

    /** 备份 TextView 的 compound drawable 着色（语音气泡喇叭图标主题着色前调用，仅首次记录）。 */
    fun captureCompoundTint(v: TextView, activity: Activity? = findActivity(v.context)) {
        val snap = getOrCreateSnapshot(v, activity)
        if (!snap.compoundTintDirty) {
            snap.compoundTintDirty = true
            snap.compoundTint = v.compoundDrawableTintList
        }
    }

    /** Backs up the background tint list before thematic tinting of the background drawable (first call only). */
    fun captureBgTint(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.bgTintDirty) {
            snap.bgTintDirty = true
            snap.bgTint = view.backgroundTintList
        }
    }

    /** 备份非 TextView 控件（MMNeat7extView 等）自身的文字颜色（仅首次记录），还原时按原值写回。 */
    fun captureNeatColor(view: View, color: Int, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.neatColorDirty) {
            snap.neatColorDirty = true
            snap.neatOrigColor = color
        }
    }

    /** 备份 TextView 文字颜色（仅首次记录）。 */
    fun captureTextColors(view: View, activity: Activity? = findActivity(view.context)) {
        val snap = getOrCreateSnapshot(view, activity)
        if (!snap.textColorsDirty && view is TextView) {
            snap.textColorsDirty = true
            snap.textColors = view.textColors
        }
    }

    /** 备份 ActionBarContainer 原始 primaryBackground（供热关总开关时通过 setPrimaryBackground 精准还原）。 */
    fun captureActionBarPrimary(
        bar: View,
        origDrawable: Drawable?,
        activity: Activity? = findActivity(bar.context)
    ) {
        val snap = getOrCreateSnapshot(bar, activity)
        if (!snap.actionBarPrimaryDirty) {
            snap.actionBarPrimaryDirty = true
            snap.actionBarPrimary = origDrawable
        }
    }

    /**
     * 替换/还原 View.background 时严格保持当前生效 padding 不变：
     * Android View.setBackgroundDrawable 会用 NinePatchDrawable / StateListDrawable 的内置 padding
     * 覆盖原有 padding，导致发现页/通讯录功能按钮在热切主题开关后向左贴边错位。
     */
    private fun setBackgroundPreservingPadding(view: View, drawable: Drawable?) {
        val pl = view.paddingLeft
        val pt = view.paddingTop
        val pr = view.paddingRight
        val pb = view.paddingBottom
        val isRel = view.isPaddingRelative
        val ps = if (isRel) view.paddingStart else pl
        val pe = if (isRel) view.paddingEnd else pr

        view.background = drawable

        if (isRel) {
            if (view.paddingStart != ps || view.paddingTop != pt || view.paddingEnd != pe || view.paddingBottom != pb) {
                view.setPaddingRelative(ps, pt, pe, pb)
            }
        } else {
            if (view.paddingLeft != pl || view.paddingTop != pt || view.paddingRight != pr || view.paddingBottom != pb) {
                view.setPadding(pl, pt, pr, pb)
            }
        }
    }

    /** 设哨兵纯色/透明背景（若已是同色 TransparentSentinelDrawable 则 O(1) 跳过）。 */
    fun setSentinelBg(
        view: View,
        color: Int = Color.TRANSPARENT,
        activity: Activity? = findActivity(view.context)
    ) {
        val cur = view.background
        if (cur is TransparentSentinelDrawable && cur.lockedColor == color) return
        captureBg(view, activity)
        setBackgroundPreservingPadding(view, TransparentSentinelDrawable(color))
    }

    /** 兼容旧调用名：把背景设为透明哨兵。 */
    fun setTransparentBackground(view: View, activity: Activity? = findActivity(view.context)) {
        setSentinelBg(view, Color.TRANSPARENT, activity)
    }

    /** 先备份再设置自定义背景。 */
    fun setBackground(view: View, drawable: Drawable?, activity: Activity? = findActivity(view.context)) {
        if (view.background === drawable) return
        captureBg(view, activity)
        setBackgroundPreservingPadding(view, drawable)
    }

    /** 先备份再隐藏纯遮罩 View（仅记录并还原本次修改的 alpha/visibility/scale）。 */
    fun hideBackdropView(view: View, activity: Activity? = findActivity(view.context)) {
        if (view.alpha != 0f) {
            captureAlpha(view, activity)
            view.alpha = 0f
        }
        val cls = view.javaClass.name
        if (cls.endsWith(".StoryMuteView")) {
            if (view.visibility != View.GONE) {
                captureVisibility(view, activity)
                view.visibility = View.GONE
            }
            if (view.scaleX != 0f || view.scaleY != 0f) {
                captureScale(view, activity)
                view.scaleX = 0f
                view.scaleY = 0f
            }
        } else {
            if (view.visibility == View.VISIBLE) {
                captureVisibility(view, activity)
                view.visibility = View.INVISIBLE
            }
        }
    }

    /** 仅设 INVISIBLE（兼容已有调用）。 */
    fun setInvisible(view: View, activity: Activity? = findActivity(view.context)) {
        hideBackdropView(view, activity)
    }

    /** 备份并替换 ListView divider 为透明哨兵（同时锁定 dividerHeight 防止行高漂移）。 */
    fun setTransparentDivider(list: ListView, activity: Activity? = findActivity(list.context)) {
        val cur = list.divider ?: return
        if (cur is TransparentSentinelDrawable) return
        capture(list, activity)
        val origHeight = list.dividerHeight
        if (list.getTag(Tags.ORIG_DIVIDER) == null) {
            list.setTag(Tags.ORIG_DIVIDER, cur to origHeight)
        }
        runCatching {
            list.divider = TransparentSentinelDrawable(Color.TRANSPARENT)
            if (list.dividerHeight != origHeight) {
                list.dividerHeight = origHeight
            }
        }
    }

    /**
     * 替换微信自定义控件（com.tencent.mm.*）内部用于 Canvas.drawRect 遮罩的 Paint 字段为 LockedTransparentPaint，
     * 同时保存原 Paint 对象以便关闭总开关时完整还原。
     */
    @Suppress("UNCHECKED_CAST")
    fun neutralizeCanvasScrimPaints(targetView: View, activity: Activity? = findActivity(targetView.context)) {
        runCatching {
            val saved = (targetView.getTag(Tags.ORIG_PAINTS) as? MutableList<Pair<Field, Paint>>)
                ?: ArrayList()
            var replacedAny = false
            var cur: Class<*>? = targetView.javaClass
            while (cur != null && cur.name.startsWith("com.tencent.mm.")) {
                for (f in cur.declaredFields) {
                    if (!Modifier.isStatic(f.modifiers) && f.type == Paint::class.java) {
                        f.isAccessible = true
                        val orig = f.get(targetView) as? Paint
                        if (orig != null && orig !is LockedTransparentPaint) {
                            if (saved.none { it.first == f }) {
                                saved.add(f to orig)
                            }
                            f.set(targetView, LockedTransparentPaint())
                            replacedAny = true
                        }
                    }
                }
                cur = cur.superclass
            }
            if (replacedAny) {
                capture(targetView, activity)
                if (targetView.getTag(Tags.ORIG_PAINTS) == null) {
                    targetView.setTag(Tags.ORIG_PAINTS, saved)
                }
                targetView.invalidate()
            }
        }
    }

    /** 还原单个 View 的原始状态，并移除备份标记。 */
    @Suppress("UNCHECKED_CAST")
    fun restoreView(view: View) {
        val snap = view.getTag(Tags.STATE_BACKUP) as? Snapshot
        view.setTag(Tags.STATE_BACKUP, null)
        view.setTag(Tags.STYLE_KEY, null)
        view.setTag(Tags.TEXT_ORIGINAL_COLOR, null)
        view.setTag(Tags.LIST_CLEANED, null)
        view.setTag(Tags.APP_PANEL_GLYPH, null)
        view.setTag(Tags.APP_PANEL_ITEM, null)
        view.setTag(Tags.APP_PANEL_STYLED, null)
        view.setTag(Tags.PAGE_ICON_KEY, null)

        val origPaints = view.getTag(Tags.ORIG_PAINTS) as? List<Pair<Field, Paint>>
        if (origPaints != null) {
            view.setTag(Tags.ORIG_PAINTS, null)
            for ((f, p) in origPaints) {
                runCatching { f.set(view, p) }
            }
        }

        val origDividerTag = view.getTag(Tags.ORIG_DIVIDER)
        if (origDividerTag != null && view is ListView) {
            view.setTag(Tags.ORIG_DIVIDER, null)
            runCatching {
                when (origDividerTag) {
                    is Pair<*, *> -> {
                        val d = origDividerTag.first as? Drawable
                        val h = (origDividerTag.second as? Int) ?: view.dividerHeight
                        view.divider = d
                        if (view.dividerHeight != h) view.dividerHeight = h
                    }
                    is Drawable -> {
                        val h = view.dividerHeight
                        view.divider = origDividerTag
                        if (view.dividerHeight != h) view.dividerHeight = h
                    }
                }
            }
        }

        if (snap != null) {
            if (snap.bgDirty) {
                runCatching { setBackgroundPreservingPadding(view, snap.background) }
            }
            if (snap.alphaDirty) {
                runCatching { view.alpha = snap.alpha }
            }
            if (snap.visibilityDirty) {
                runCatching { view.visibility = snap.visibility }
            }
            if (snap.scaleDirty) {
                runCatching { view.scaleX = snap.scaleX }
                runCatching { view.scaleY = snap.scaleY }
            }
            if (snap.accessibilityDirty) {
                runCatching { view.importantForAccessibility = snap.importantForAccessibility }
            }
            if (snap.textColorsDirty && snap.textColors != null && view is TextView) {
                runCatching { view.setTextColor(snap.textColors) }
            }
            if (snap.actionBarPrimaryDirty) {
                runCatching {
                    val m = view.javaClass.getMethod("setPrimaryBackground", Drawable::class.java)
                    m.invoke(view, snap.actionBarPrimary)
                }
            }
            if (snap.neatColorDirty) {
                runCatching { ChatBubbleModule.setNeatTextColorRaw(view, snap.neatOrigColor) }
            }
            if (snap.colorFilterDirty && view is android.widget.ImageView) {
                runCatching { view.colorFilter = snap.colorFilter }
            }
            if (snap.drawableDirty && view is android.widget.ImageView) {
                runCatching {
                    if (snap.imgTintDirty) view.imageTintList = snap.imgTint
                    if (snap.imgCfDirty) view.colorFilter = snap.imgCf
                    view.setImageDrawable(snap.drawableOrig)
                }
            }
            if (snap.compoundTintDirty && view is TextView) {
                runCatching { view.compoundDrawableTintList = snap.compoundTint }
            }
            if (snap.bgTintDirty) {
                runCatching { view.backgroundTintList = snap.bgTint }
            }
            if (snap.paddingDirty) {
                runCatching {
                    if (snap.paddingRelative) {
                        view.setPaddingRelative(snap.padStart, snap.padTop, snap.padEnd, snap.padBottom)
                    } else {
                        view.setPadding(snap.padLeft, snap.padTop, snap.padRight, snap.padBottom)
                    }
                }
            }
        }
        view.invalidate()
    }

    /** 还原整个 Activity 上所有被主题改动过的原生 View 与窗口背景。 */
    fun restoreActivity(activity: Activity) {
        val views = trackedViews.remove(activity)?.toList().orEmpty()
        for (v in views) {
            restoreView(v)
        }
        val winSnap = windowSnapshots.remove(activity)
        if (winSnap != null) {
            val window = activity.window
            if (window != null) {
                val isNight = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                runCatching { window.setBackgroundDrawable(winSnap.windowBackground) }
                // 避免在浅色模式下把 onCreate 阶段捕获到的默认纯黑 statusBarColor/navBarColor 刷回黑条
                val safeStatusColor = if (!isNight && winSnap.statusBarColor == Color.BLACK) {
                    Color.TRANSPARENT
                } else {
                    winSnap.statusBarColor
                }
                val safeNavColor = if (!isNight && winSnap.navigationBarColor == Color.BLACK) {
                    Color.TRANSPARENT
                } else {
                    winSnap.navigationBarColor
                }
                @Suppress("DEPRECATION")
                runCatching { window.statusBarColor = safeStatusColor }
                @Suppress("DEPRECATION")
                runCatching { window.navigationBarColor = safeNavColor }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching {
                        val controller = window.insetsController
                        if (controller != null) {
                            val lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                            controller.setSystemBarsAppearance(if (isNight) 0 else lightMask, lightMask)
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    winSnap.navigationBarContrastEnforced?.let {
                        runCatching { window.isNavigationBarContrastEnforced = it }
                    }
                    winSnap.statusBarContrastEnforced?.let {
                        runCatching { window.isStatusBarContrastEnforced = it }
                    }
                }
            }
        }
    }

    fun findActivity(context: Context?): Activity? {
        var ctx = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }
}
