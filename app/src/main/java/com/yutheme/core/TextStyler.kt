package com.yutheme.core

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * 全局文字对比度与三阶色值映射器（对标 DXWeChat 多控件覆盖 + 深浅模式双向对比度修正）。
 *
 * 解决痛点：
 *  1. 覆盖全部 4 类微信文字渲染控件：
 *     - android.widget.TextView（含 setTextColor 实时拦截 + 树遍历）
 *     - com.tencent.mm.ui.base.NoMeasuredTextView（消息列表联系人名、最后一条消息与时间）
 *     - com.tencent.mm.ui.AddressView（通讯录姓名）
 *     - MMNeat7extView / NeatTextView（仅非聊天气泡场景）
 *  2. 彻底解决「深色模式下白字贴浅壁纸看不见」与「黑底黑字」：
 *     中性底板全部透出壁纸后，所有中性色文字（无论原本是日间黑灰还是夜间白灰）
 *     统一按原视觉层级（主/副/辅）映射到主题包的 textPrimary / textSecondary / textTertiary。
 *  3. 严格保护彩色文字（未读红/品牌绿/链接蓝）、带彩色实心底板的徽章与按钮白字、
 *     聊天气泡内部、悬浮底栏与下拉小程序暗色面板（TaskBarContainer）。
 */
object TextStyler {
    private const val TAG = "YuTheme"
    private const val NEUTRAL_TOLERANCE = 28

    private val internalSet = ThreadLocal<Boolean>()

    @Volatile
    private var nmGetColor: Method? = null

    @Volatile
    private var nmSetColor: Method? = null

    private val neatGetColorCache = ConcurrentHashMap<Class<*>, Optional<Method>>()
    private val neatSetColorCache = ConcurrentHashMap<Class<*>, Optional<Method>>()
    private val addressReflectCache = ConcurrentHashMap<Class<*>, AddressReflect>()

    private class AddressReflect(
        val setNickCsl: Method?,
        val setTextColorInt: Method?,
        val paintFields: List<Field>,
        val colorIntFields: List<Field>
    )

    fun install() {
        runCatching {
            XposedBridge.hookAllMethods(TextView::class.java, "setTextColor", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeEngine.isActive() || internalSet.get() == true) return
                    val tv = param.thisObject as? TextView ?: return
                    val act = ViewStateBackup.findActivity(tv.context)
                    if (!PageScope.isSupportedActivity(act)) return
                    if (isProtectedText(tv)) return
                    val session = ThemeEngine.session ?: return
                    val arg = param.args.getOrNull(0) ?: return
                    val mapped = when (arg) {
                        is Int -> mapColor(arg, session)
                        is ColorStateList -> mapStateList(arg, session)
                        else -> null
                    }
                    if (mapped != null) {
                        ViewStateBackup.captureTextColors(tv, act)
                        param.args[0] = mapped
                    }
                }
            })
            Log.i(TAG, "TextStyler hooks installed")
        }.onFailure { Log.w(TAG, "install TextStyler failed: ${it.message}") }
    }

    /** 递归补刷支持页面内全部 4 类微信文字控件。 */
    fun applyTree(root: View, activity: Activity, session: ThemeSession, maxDepth: Int = 18) {
        walk(root, activity, session, maxDepth)
    }

    /** 为聊天输入框设置与主题壁纸对比清晰的正文与提示字色。 */
    fun styleEditText(et: EditText, activity: Activity?, session: ThemeSession) {
        ViewStateBackup.captureTextColors(et, activity)
        internalSet.set(true)
        try {
            if (et.currentTextColor != session.textPrimary) {
                et.setTextColor(session.textPrimary)
            }
            et.setHintTextColor(session.textTertiary)
        } finally {
            internalSet.set(false)
        }
    }

    /** 单个 TextView 补刷入口（供 ChatFooter 等局部模块直接调用）。 */
    fun applySingleText(tv: TextView, activity: Activity, session: ThemeSession) {
        applyTextView(tv, activity, session)
    }

    /** 绕过 setTextColor 映射钩子写入精确色值（气泡文字等需要偏离 textPrimary 的场景）。 */
    fun withRawColor(action: () -> Unit) {
        val prev = internalSet.get()
        internalSet.set(true)
        try {
            action()
        } finally {
            internalSet.set(prev)
        }
    }

    private fun walk(v: View, activity: Activity, session: ThemeSession, depthLeft: Int) {
        if (depthLeft < 0 || v.visibility == View.GONE) return
        if (isProtectedContainer(v)) return

        if (v is TextView) {
            applyTextView(v, activity, session)
            return
        }

        val clsName = v.javaClass.name
        if (clsName.endsWith(".NoMeasuredTextView")) {
            applyNoMeasuredText(v, activity, session)
            return
        }
        if (clsName.endsWith(".AddressView")) {
            applyAddressView(v, activity, session)
            return
        }
        if (clsName.contains("MMNeat7extView") || clsName.endsWith(".NeatTextView")) {
            applyNeatTextView(v, activity, session)
            return
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                walk(v.getChildAt(i) ?: continue, activity, session, depthLeft - 1)
            }
        }
    }

    private fun applyTextView(tv: TextView, activity: Activity, session: ThemeSession) {
        if (isProtectedText(tv)) return
        val styleTag = session.styleKey + ":text"
        val cur = tv.currentTextColor
        // 即使 styleTag 匹配，若发现颜色被微信刷回低对比色仍会重刷
        if (tv.getTag(Tags.STYLE_KEY) == styleTag && !needsContrastFix(cur, session)) return

        val origList = (tv.getTag(Tags.TEXT_ORIGINAL_COLOR) as? ColorStateList) ?: tv.textColors ?: return
        val mapped = mapStateList(origList, session) ?: mapColor(origList.defaultColor, session)?.let {
            ColorStateList.valueOf(it)
        }
        tv.setTag(Tags.STYLE_KEY, styleTag)
        if (mapped == null) return

        ViewStateBackup.captureTextColors(tv, activity)
        if (tv.getTag(Tags.TEXT_ORIGINAL_COLOR) == null) {
            tv.setTag(Tags.TEXT_ORIGINAL_COLOR, origList)
        }
        internalSet.set(true)
        try {
            tv.setTextColor(mapped)
        } finally {
            internalSet.set(false)
        }
    }

    private fun applyNoMeasuredText(v: View, activity: Activity, session: ThemeSession) {
        runCatching {
            val getColor = nmGetColor ?: v.javaClass.getMethod("getCurrentTextColor").also { nmGetColor = it }
            val setColor = nmSetColor
                ?: v.javaClass.getMethod("setTextColor", Int::class.javaPrimitiveType).also { nmSetColor = it }
            val curColor = (getColor.invoke(v) as? Number)?.toInt() ?: return
            val orig = (v.getTag(Tags.TEXT_ORIGINAL_COLOR) as? Int) ?: curColor
            val mapped = mapColor(orig, session) ?: mapColor(curColor, session) ?: return
            if (curColor != mapped) {
                ViewStateBackup.captureTextColors(v, activity)
                if (v.getTag(Tags.TEXT_ORIGINAL_COLOR) == null) {
                    v.setTag(Tags.TEXT_ORIGINAL_COLOR, curColor)
                }
                setColor.invoke(v, mapped)
            }
        }
    }

    private fun applyAddressView(v: View, activity: Activity, session: ThemeSession) {
        runCatching {
            val ref = getAddressReflect(v.javaClass)
            var changed = false
            if (ref.setNickCsl != null) {
                ref.setNickCsl.invoke(v, ColorStateList.valueOf(session.textPrimary))
                changed = true
            } else if (ref.setTextColorInt != null) {
                ref.setTextColorInt.invoke(v, session.textPrimary)
                changed = true
            }
            for (pf in ref.paintFields) {
                val p = runCatching { pf.get(v) as? Paint }.getOrNull() ?: continue
                val cur = p.color
                if (isNeutralOrZero(cur)) {
                    val isDesc = pf.name.contains("desc", ignoreCase = true) ||
                        pf.name.contains("sub", ignoreCase = true)
                    val want = if (isDesc) session.textSecondary else session.textPrimary
                    if (cur != want) {
                        p.color = want
                        changed = true
                    }
                }
            }
            for (cf in ref.colorIntFields) {
                val cur = runCatching { cf.getInt(v) }.getOrNull() ?: continue
                if (Color.alpha(cur) >= 60 && isNeutralOrZero(cur)) {
                    val isDesc = cf.name.contains("desc", ignoreCase = true) ||
                        cf.name.contains("sub", ignoreCase = true)
                    val want = if (isDesc) session.textSecondary else session.textPrimary
                    if (cur != want) {
                        cf.setInt(v, want)
                        changed = true
                    }
                }
            }
            if (changed) {
                ViewStateBackup.captureTextColors(v, activity)
                v.invalidate()
            }
        }
    }

    private fun applyNeatTextView(v: View, activity: Activity, session: ThemeSession) {
        if (isProtectedText(v)) return
        runCatching {
            val cls = v.javaClass
            val getColor = neatGetColorCache.computeIfAbsent(cls) { c ->
                Optional.ofNullable(runCatching { c.getMethod("getCurrentTextColor") }.getOrNull())
            }.orElse(null) ?: return
            val setColor = neatSetColorCache.computeIfAbsent(cls) { c ->
                Optional.ofNullable(
                    runCatching { c.getMethod("setTextColor", Int::class.javaPrimitiveType) }.getOrNull()
                )
            }.orElse(null) ?: return

            val curColor = (getColor.invoke(v) as? Number)?.toInt() ?: return
            val mapped = mapColor(curColor, session) ?: return
            if (curColor != mapped) {
                ViewStateBackup.captureTextColors(v, activity)
                setColor.invoke(v, mapped)
                v.invalidate()
            }
        }
    }

    private fun getAddressReflect(cls: Class<*>): AddressReflect {
        return addressReflectCache.computeIfAbsent(cls) { c ->
            val setNick = runCatching {
                c.getMethod("setNickNameTextColor", ColorStateList::class.java)
            }.getOrNull()
            val setInt = runCatching {
                c.getMethod("setTextColor", Int::class.javaPrimitiveType)
            }.getOrNull()
            val paints = ArrayList<Field>()
            val ints = ArrayList<Field>()
            var cur: Class<*>? = c
            while (cur != null && cur.name.startsWith("com.tencent.mm.")) {
                for (f in cur.declaredFields) {
                    if (Modifier.isStatic(f.modifiers)) continue
                    if (f.type == Paint::class.java) {
                        f.isAccessible = true
                        paints.add(f)
                    } else if (f.type == Int::class.javaPrimitiveType &&
                        f.name.contains("color", ignoreCase = true)
                    ) {
                        f.isAccessible = true
                        ints.add(f)
                    }
                }
                cur = cur.superclass
            }
            AddressReflect(setNick, setInt, paints, ints)
        }
    }

    private fun needsContrastFix(color: Int, session: ThemeSession): Boolean {
        val a = Color.alpha(color)
        if (a < 24) return false
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        if (max(r, max(g, b)) - min(r, min(g, b)) > NEUTRAL_TOLERANCE) return false
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        return if (session.isLightTheme) lum >= 185 else lum <= 90
    }

    private fun isNeutralOrZero(color: Int): Boolean {
        if (Color.alpha(color) == 0) return true
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        return max(r, max(g, b)) - min(r, min(g, b)) <= 36
    }

    /**
     * 把任意中性色文字（同时支持日间黑灰与夜间白灰）按视觉语义层级映射到主题三阶色；
     * 返回 null 表示保留原色（彩色品牌/状态文字或无需修改）。
     */
    fun mapColor(color: Int, session: ThemeSession): Int? {
        val a = Color.alpha(color)
        if (a < 24) return null
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        // 彩色文字（未读红、品牌绿、链接蓝、橙色提示）原样保留
        if (chroma > NEUTRAL_TOLERANCE) return null

        val lum = (r * 299 + g * 587 + b * 114) / 1000 // 0..255
        val tier: Int = if (lum >= 180) {
            // 微信深色模式下的亮白/浅灰字：按不透明度与亮度判断层级
            when {
                a >= 200 && lum >= 220 -> 0 // 主文字（如 #CCFFFFFF / #E6FFFFFF / #FFFFFFFF）
                a >= 115 || lum >= 195 -> 1 // 副文字
                else -> 2                   // 弱辅文字
            }
        } else {
            // 微信浅色模式下的黑/深灰/浅灰字：按综合黑度判断层级
            val darkness = (a / 255f) * (1f - lum / 255f)
            when {
                darkness >= 0.62f -> 0
                darkness >= 0.34f -> 1
                else -> 2
            }
        }

        val out = when (tier) {
            0 -> session.textPrimary
            1 -> session.textSecondary
            else -> session.textTertiary
        }
        return if (out == color) null else out
    }

    @Suppress("UNCHECKED_CAST")
    private fun mapStateList(list: ColorStateList, session: ThemeSession): ColorStateList? {
        val stateArray = runCatching {
            ColorStateList::class.java.getMethod("getStates").invoke(list) as? Array<IntArray>
        }.getOrNull() ?: return null
        if (stateArray.isEmpty()) return null
        val colors = IntArray(stateArray.size)
        var changed = false
        for (i in stateArray.indices) {
            val original = list.getColorForState(stateArray[i], list.defaultColor)
            val mapped = mapColor(original, session)
            colors[i] = mapped ?: original
            if (mapped != null) changed = true
        }
        return if (changed) ColorStateList(stateArray, colors) else null
    }

    private fun isProtectedContainer(v: View): Boolean {
        if (v.getTag(Tags.FLOATING_BAR) == true || v.getTag(Tags.BACKGROUND_VIEW) == true) return true
        val n = v.javaClass.name
        return n.contains("TaskBar") ||
            n.contains("AppBrand") ||
            n.contains("WeApp") ||
            n.contains("MMChattingListView") ||
            n.contains("ChattingListView") ||
            n.contains("ChattingItem") ||
            n.contains("BubbleCornorLayout") ||
            n.endsWith(".LauncherUIBottomTabView")
    }

    private fun isProtectedText(view: View): Boolean {
        // 保护带彩色实心底板的徽章、红点数字、绿色「发送/登录」按钮，绝不把白字刷黑
        if (view is TextView && isColoredBadgeOrButton(view)) return true
        var cur: View? = view
        var depth = 0
        while (cur != null && depth < 12) {
            if (isProtectedContainer(cur)) return true
            cur = cur.parent as? View
            depth++
        }
        return false
    }

    private fun isColoredBadgeOrButton(tv: TextView): Boolean {
        if (tv is Button && tv !is EditText) {
            val bg = tv.background
            if (bg != null && !ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = false)) {
                return true
            }
        }
        val bg = tv.background
        if (bg != null && !ListSurfaceHelper.isOurDrawable(bg)) {
            val txt = tv.text?.toString()?.trim().orEmpty()
            if (txt.isNotEmpty() && txt.length <= 4 && txt.all { it.isDigit() || it == '+' }) {
                return true
            }
            if (bg is StateListDrawable) {
                val cur = runCatching { bg.current }.getOrNull()
                if (cur is ColorDrawable && Color.alpha(cur.color) < 20) return false
            }
            val dp = tv.resources.displayMetrics.density
            if (tv.width in 1..(130 * dp).toInt() && !ListSurfaceHelper.isNeutralDrawable(bg, allowComplex = false)) {
                return true
            }
        }
        return false
    }
}
