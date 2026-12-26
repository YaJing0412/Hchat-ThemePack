package com.yutheme.core

import android.app.Activity
import android.content.res.ColorStateList
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * 聊天气泡主题化模块：把微信原生气泡（MMNeat7extView + 原生 BubbleDrawable）替换为
 * 主题包驱动的 [BubbleDrawable]（图片九宫格或 token 圆角纯色），并同步气泡文字颜色。
 *
 *  - 接入点：聊天消息列表（ScrollControlRecyclerView）的 OnChildAttachStateChangeListener，
 *    新进入/滚动复用/重新绑定的消息行挂载瞬间完成替换；同时在 applyToHost 时全量补扫当前可见行。
 *  - 方向判定：结构化比较消息行内「头像」与「气泡」的顶层子 View 索引（头像在气泡右侧 = 发出），
 *    不依赖首帧布局坐标，避免滑入动画/复用导致方向错乱。
 *  - 防回弹：替换后的气泡登记到 GuardRegistry（KIND_BUBBLE），PreDraw 每帧 O(1) 检查背景是否被微信刷回；
 *    主题热加载时 updateSession；关闭总开关时由 ViewStateBackup 还原原生气泡背景/padding/文字色。
 */
object ChatBubbleModule {
    private const val TAG = "YuTheme"

    private var listRef: WeakReference<ViewGroup>? = null
    private val wrappedCache = ConcurrentHashMap<Class<*>, Optional<Method>>()
    private val setColorCache = ConcurrentHashMap<Class<*>, Optional<Method>>()
    private val wrappedFieldCache = ConcurrentHashMap<Class<*>, Optional<Field>>()
    private val getColorCache = ConcurrentHashMap<Class<*>, Optional<Method>>()

    /**
     * 聊天列表 RecycleView.onChildAttachedToWindow 回调（由 HomePagesModule 的定向 Hook 转发）：
     * 新进入 / 滚动复用 / 数据刷新重新挂载的消息行都会走到这里。
     */
    fun onRowAttached(row: View) {
        if (!ThemeEngine.isActive()) return
        val act = ViewStateBackup.findActivity(row.context) ?: return
        if (!PageScope.isSupportedActivity(act)) return
        val session = ThemeEngine.session ?: return
        val decor = act.window?.decorView as? ViewGroup
        styleRow(row, act, decor, session)
    }

    /** 对当前聊天宿主内的消息列表：刷新所有可见消息行（新行由 onRowAttached 接力）。 */
    fun applyToHost(activity: Activity, decor: ViewGroup, host: ViewGroup, session: ThemeSession) {
        val lists = ArrayList<View>(2)
        PageScope.collectByClassName(host, "ScrollControlRecyclerView", lists, maxDepth = 18)
        if (lists.isEmpty()) {
            val container = PageScope.findFirstByClassName(host, "MMChattingListView", maxDepth = 18)
            if (container != null) collectRecyclerViews(container, lists, 0)
        }
        for (l in lists) {
            val vg = l as? ViewGroup ?: continue
            if (l.getTag(Tags.BUBBLE_WATCHED) != true) {
                l.setTag(Tags.BUBBLE_WATCHED, true)
                Log.i(TAG, "bubble list attached: ${l.javaClass.simpleName} children=${vg.childCount}")
            }
            listRef = WeakReference(vg)
            styleChildren(vg, activity, decor, session)
        }
    }

    /** PreDraw 慢路径兜底：滚动/复用新增的行没被 RecycleView Hook 捕获时，按当前可见子项补刷。 */
    fun refreshVisible(host: View, activity: Activity, decor: ViewGroup, session: ThemeSession) {
        var vg = listRef?.get()
        if (vg == null || !vg.isAttachedToWindow) {
            val lists = ArrayList<View>(2)
            PageScope.collectByClassName(host, "ScrollControlRecyclerView", lists, maxDepth = 18)
            if (lists.isEmpty()) {
                val container = PageScope.findFirstByClassName(host, "MMChattingListView", maxDepth = 18)
                if (container != null) collectRecyclerViews(container, lists, 0)
            }
            vg = lists.firstOrNull() as? ViewGroup ?: return
            listRef = WeakReference(vg)
        }
        styleChildren(vg, activity, decor, session)
    }

    private fun styleChildren(vg: ViewGroup, activity: Activity?, decor: ViewGroup?, session: ThemeSession) {
        val n = vg.childCount
        for (i in 0 until n) {
            val row = vg.getChildAt(i) ?: continue
            runCatching { styleRow(row, activity, decor, session) }
        }
    }

    private fun collectRecyclerViews(v: View, out: MutableList<View>, depth: Int) {
        if (depth > 12) return
        if (v.javaClass.name.contains("RecyclerView")) {
            out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectRecyclerViews(v.getChildAt(i) ?: continue, out, depth + 1)
            }
        }
    }

    /** 扫描单个消息行，找出气泡视图并逐个替换。 */
    fun styleRow(row: View, activity: Activity?, decor: ViewGroup?, session: ThemeSession) {
        val bubbles = ArrayList<View>(2)
        collectBubbles(row, bubbles, 0)
        if (bubbles.isEmpty()) return
        val avatar = findAvatar(row, 0)
        for (b in bubbles) {
            val out = resolveOutgoing(row, b, avatar)
            when {
                b is TextView && isVoiceBubble(b) -> applyVoice(b, out, activity, decor, session)
                isCallBubble(b) -> applyCall(b, out, activity, decor, session)
                else -> applyBubble(b, out, activity, decor, session)
            }
        }
    }

    private fun collectBubbles(v: View, out: MutableList<View>, depth: Int) {
        if (depth > 12) return
        if (isBubbleView(v) || isVoiceBubble(v) || isCallBubble(v)) {
            out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectBubbles(v.getChildAt(i) ?: continue, out, depth + 1)
            }
        }
    }

    /**
     * 语音/视频通话记录气泡识别：微信 8.0.81 的容器是普通 LinearLayout（背景 StateListDrawable，发出绿/接收白），
     * 直接子项为「普通 TextView（通话时长 00:46 / 对方已拒绝 / 对方无应答 / 忙线未接听…）」+
     * 「带 VectorDrawable 背景的 65×65 LinearLayout（听筒图标）」。文本气泡/语音气泡不满足此结构。
     */
    private val CALL_TEXT_RE = Regex("通话时长|对方已拒绝|对方无应答|忙线未接听|未接听|已取消|已挂断|通话中断|语音通话|视频通话|已拒绝")

    fun isCallBubble(v: View): Boolean {
        if (v !is ViewGroup || v is TextView) return false
        if (v.background is BubbleDrawable && v.getTag(Tags.BUBBLE_VIEW) != null) return true
        if (v.javaClass != android.widget.LinearLayout::class.java) return false
        if (v.background == null) return false
        if (v.childCount < 2 || v.childCount > 4) return false
        var textOk = false
        var iconOk = false
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i) ?: continue
            if (c is TextView) {
                val t = c.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty() && CALL_TEXT_RE.containsMatchIn(t)) textOk = true
            } else if (c is ViewGroup && c.background != null) {
                iconOk = true
            }
        }
        return textOk && iconOk
    }

    /**
     * 语音气泡识别：语音消息行里承载气泡背景的是普通 TextView（非 Neat7extView），
     * 特征为「原生 TextView + 有背景（StateListDrawable/BubbleDrawable）+ 带右侧 compound drawable（声波图标）」。
     */
    fun isVoiceBubble(v: View): Boolean {
        if (v !is TextView) return false
        if (v.javaClass != TextView::class.java) return false
        if (v.getTag(Tags.BUBBLE_VIEW) != null && v.background is BubbleDrawable) return true
        if (v.background == null) return false
        if (!v.text.isNullOrEmpty()) return false
        val cds = v.compoundDrawables ?: return false
        return cds.any { it != null }
    }

    /**
     * 识别气泡文本视图：聊天消息行内的 MMNeat7extView / NeatTextView，且背景非空。
     * 微信 8.0.81 的原生气泡背景是 StateListDrawable（内部含普通/按下态气泡），类名不再叫 BubbleDrawable，
     * 因此以「文本控件类型 + 有背景 + 位于带头像的消息行」为准；系统提示行不含该控件类型。
     */
    private fun isBubbleView(v: View): Boolean {
        val n = v.javaClass.name
        if (!n.contains("Neat7extView") && !n.contains("NeatTextView")) return false
        if (v.getTag(Tags.BUBBLE_VIEW) != null) return true
        if (v.background is BubbleDrawable) return true
        return v.background != null
    }

    private fun findAvatar(v: View, depth: Int): View? {
        if (depth > 10) return null
        val n = v.javaClass.name
        if (n.contains("ChattingAvatarImageView") || n.endsWith(".AvatarImageView")) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findAvatar(v.getChildAt(i) ?: continue, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /** 头像在气泡右侧 = 发出（out）；在左侧 = 接收（in）。 */
    private fun resolveOutgoing(row: View, bubble: View, avatar: View?): Boolean {
        if (row is ViewGroup && avatar != null) {
            val ai = topChildIndex(row, avatar)
            val bi = topChildIndex(row, bubble)
            if (ai >= 0 && bi >= 0 && ai != bi) return ai > bi
        }
        // 兜底：按屏幕水平位置（气泡中心在屏幕右半侧视为发出）
        val root = row.rootView ?: return false
        val rw = root.width
        if (rw > 0) {
            val loc = IntArray(2)
            bubble.getLocationOnScreen(loc)
            val cx = loc[0] + bubble.width / 2f
            return cx > rw / 2f
        }
        return false
    }

    private fun topChildIndex(row: ViewGroup, v: View): Int {
        var cur: View = v
        var guard = 0
        while (guard < 14) {
            val p = cur.parent as? View ?: return -1
            if (p === row) return row.indexOfChild(cur)
            cur = p
            guard++
        }
        return -1
    }

    /** GuardRegistry 快路径回调：背景被微信刷回原生时按记录的方向重新替换。 */
    fun restyleFromGuard(v: View, activity: Activity?, session: ThemeSession) {
        val tag = v.getTag(Tags.BUBBLE_VIEW)
        val out = when (tag) {
            is Boolean -> tag
            is Int -> tag == 1
            else -> {
                val root = v.rootView
                val rw = root?.width ?: 0
                if (rw > 0) {
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    (loc[0] + v.width / 2f) > rw / 2f
                } else false
            }
        }
        val decor = activity?.window?.decorView as? ViewGroup
        when {
            v is TextView && isVoiceBubble(v) -> applyVoice(v, out, activity, decor, session)
            isCallBubble(v) -> applyCall(v, out, activity, decor, session)
            else -> applyBubble(v, out, activity, decor, session)
        }
    }

    /**
     * 语音气泡主题化：把原生绿色/白色圆角底换成主题 [BubbleDrawable]，声波图标与时长文字按 in/out 用气泡文字色。
     * 不改 padding（保留微信原生的 32,22，保证声波图标与右侧时长标签位置不变）。
     */
    private fun applyVoice(v: TextView, out: Boolean, activity: Activity?, decor: ViewGroup?, session: ThemeSession) {
        val suffix = if (out) ":bubbleOut" else ":bubbleIn"
        val cur = v.background
        if (cur is BubbleDrawable && cur.outgoing == out && cur.styleKey == session.styleKey + suffix) {
            applyVoiceForeColor(v, out, session, activity)
            if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_BUBBLE)
            return
        }
        ViewStateBackup.captureBg(v, activity)
        v.setTag(Tags.BUBBLE_VIEW, if (out) 1 else 0)
        Log.i(TAG, "voice bubble replaced: out=$out size=${v.width}x${v.height} old=${cur?.javaClass?.simpleName}")
        ViewStateBackup.setBackground(v, BubbleDrawable(session, out), activity)
        applyVoiceForeColor(v, out, session, activity)
        if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_BUBBLE)
        v.invalidate()
    }

    /** 语音气泡前景色：compound drawable（声波）tint + 同行时长标签文字色。 */
    private fun applyVoiceForeColor(v: TextView, out: Boolean, session: ThemeSession, activity: Activity?) {
        val color = if (out) session.bubbleOutText else session.bubbleInText
        runCatching {
            ViewStateBackup.captureCompoundTint(v, activity)
            v.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(color)
            v.invalidate()
        }
        val parent = v.parent as? ViewGroup
        val grand = parent?.parent as? ViewGroup ?: return
        for (i in 0 until grand.childCount) {
            val c = grand.getChildAt(i) as? TextView ?: continue
            if (c === v) continue
            if (c.javaClass != TextView::class.java) continue
            if (c.visibility != View.VISIBLE) continue
            if (c.text.isNullOrBlank()) continue
            if (c.currentTextColor != color) {
                ViewStateBackup.captureTextColors(c, activity)
                c.setTextColor(color)
            }
            c.invalidate()
        }
    }

    /**
     * 语音/视频通话记录气泡主题化：外层 LinearLayout 的背景换成主题 [BubbleDrawable]（不改 padding，
     * 保留原生 46,22 让听筒图标与文字位置不变）；气泡内文字与听筒图标按 in/out 用气泡文字色。
     */
    private fun applyCall(v: View, out: Boolean, activity: Activity?, decor: ViewGroup?, session: ThemeSession) {
        val key = session.styleKey + (if (out) ":bubbleOut" else ":bubbleIn")
        val cur = v.background
        if (cur is BubbleDrawable && cur.outgoing == out && cur.styleKey == key) {
            applyCallForeColor(v as ViewGroup, out, session, activity)
            if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_BUBBLE)
            return
        }
        ViewStateBackup.captureBg(v, activity)
        v.setTag(Tags.BUBBLE_VIEW, if (out) 1 else 0)
        Log.i(TAG, "call bubble replaced: out=$out size=${v.width}x${v.height} old=${cur?.javaClass?.simpleName}")
        ViewStateBackup.setBackground(v, BubbleDrawable(session, out), activity)
        applyCallForeColor(v as ViewGroup, out, session, activity)
        if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_BUBBLE)
        v.invalidate()
    }

    /** 通话气泡前景色：文字 TextView 改气泡文字色；听筒图标（带 VectorDrawable 背景的 LinearLayout）用 backgroundTintList 着色。 */
    private fun applyCallForeColor(v: ViewGroup, out: Boolean, session: ThemeSession, activity: Activity?) {
        val color = if (out) session.bubbleOutText else session.bubbleInText
        val tint = ColorStateList.valueOf(color)
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i) ?: continue
            if (c is TextView) {
                if (c.currentTextColor != color) {
                    ViewStateBackup.captureTextColors(c, activity)
                    runCatching { TextStyler.withRawColor { c.setTextColor(color) } }
                        .onFailure { c.setTextColor(color) }
                }
                c.invalidate()
            } else if (c.background != null) {
                runCatching {
                    if (c.backgroundTintList != tint) {
                        ViewStateBackup.captureBgTint(c, activity)
                        c.backgroundTintList = tint
                    }
                    c.invalidate()
                }.onFailure { Log.w(TAG, "call icon tint failed: ${it.message}") }
            }
        }
    }

    private fun applyBubble(v: View, out: Boolean, activity: Activity?, decor: ViewGroup?, session: ThemeSession) {
        val key = session.styleKey + (if (out) ":bubbleOut" else ":bubbleIn")
        val cur = v.background
        if (cur is BubbleDrawable && cur.styleKey == key) {
            // 背景已是最新主题：只补刷可能被复用改回的文字色/内外边距
            applyBubbleMetrics(v, session, out)
            applyBubbleTextColor(v, out, session, activity)
            if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_BUBBLE)
            return
        }
        ViewStateBackup.captureBg(v, activity)
        ViewStateBackup.capturePadding(v, activity)
        v.setTag(Tags.BUBBLE_VIEW, if (out) 1 else 0)
        Log.i(TAG, "bubble replaced: out=$out size=${v.width}x${v.height} old=${cur?.javaClass?.simpleName}")
        ViewStateBackup.setBackground(v, BubbleDrawable(session, out), activity)
        applyBubbleMetrics(v, session, out)
        applyBubbleTextColor(v, out, session, activity)
        if (decor != null) GuardRegistry.register(decor, v, GuardRegistry.KIND_BUBBLE)
        v.invalidate()
    }

    private fun applyBubbleMetrics(v: View, session: ThemeSession, out: Boolean) {
        val hasPatch = if (out) session.bubbleOutPatch != null else session.bubbleInPatch != null
        val tail = if (hasPatch || !session.bubbleTail) 0 else session.bubbleTailPx.toInt()
        val left = session.bubblePadHPx + if (!out) tail else 0
        val right = session.bubblePadHPx + if (out) tail else 0
        val top = session.bubblePadVPx
        val bottom = session.bubblePadVPx
        if (v.paddingLeft != left || v.paddingTop != top || v.paddingRight != right || v.paddingBottom != bottom) {
            v.setPadding(left, top, right, bottom)
        }
    }

    private fun applyBubbleTextColor(v: View, out: Boolean, session: ThemeSession, activity: Activity?) {
        val color = if (out) session.bubbleOutText else session.bubbleInText
        runCatching {
            val wrapped = wrappedTextView(v)
            if (wrapped != null) {
                if (wrapped.currentTextColor != color) {
                    ViewStateBackup.captureTextColors(wrapped, activity)
                    wrapped.setTextColor(color)
                }
                wrapped.invalidate()
            }
            val curNeat = getNeatColor(v)
            if (curNeat != null) ViewStateBackup.captureNeatColor(v, curNeat, activity)
            val m = setColorMethod(v.javaClass)
            if (m != null) m.invoke(v, color)
            v.invalidate()
        }.onFailure { Log.w(TAG, "bubble text color failed: ${it.message}") }
    }

    private fun getNeatColor(v: View): Int? {
        val cls = v.javaClass
        val m = getColorCache.computeIfAbsent(cls) { c ->
            Optional.ofNullable(findMethod(c, "getCurrentTextColor"))
        }.orElse(null) ?: return null
        return runCatching { (m.invoke(v) as? Number)?.toInt() }.getOrNull()
    }

    /** 还原 MMNeat7extView 自身记录的文字颜色（关闭总开关时由 ViewStateBackup 调用）。 */
    fun setNeatTextColorRaw(v: View, color: Int) {
        runCatching {
            val m = setColorMethod(v.javaClass) ?: return
            m.invoke(v, color)
            v.invalidate()
        }
    }

    private fun wrappedTextView(v: View): TextView? {
        if (v is TextView) return v
        val cls = v.javaClass
        val m = wrappedCache.computeIfAbsent(cls) { c ->
            Optional.ofNullable(findMethod(c, "getWrappedTextView"))
        }.orElse(null)
        if (m != null) {
            val r = runCatching { m.invoke(v) }.getOrNull()
            if (r is TextView) return r
        }
        val f = wrappedFieldCache.computeIfAbsent(cls) { c ->
            Optional.ofNullable(
                runCatching {
                    c.getDeclaredField("f").apply { isAccessible = true }
                }.getOrNull()
            )
        }.orElse(null)
        if (f != null) {
            val r = runCatching { f.get(v) }.getOrNull()
            if (r is TextView) return r
        }
        return null
    }

    private fun setColorMethod(cls: Class<*>): Method? {
        return setColorCache.computeIfAbsent(cls) { c ->
            Optional.ofNullable(findMethod(c, "setTextColor", Int::class.javaPrimitiveType!!))
        }.orElse(null)
    }

    private fun findMethod(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            val m = runCatching {
                c!!.getDeclaredMethod(name, *params).apply { isAccessible = true }
            }.getOrNull()
            if (m != null) return m
            c = c.superclass
        }
        return null
    }
}
