package com.yutheme.core

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.widget.TextView
import com.yutheme.theme.ThemeSession
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 聊天气泡：替换微信 MessageBubbleDrawable 为 [BubbleDrawable]（主题色圆角），
 * 并把气泡文字颜色改成主题定义（右侧白字、左侧深字）。
 *
 * 微信 8.0.80 的气泡文本视图是 com.tencent.mm.ui.widget.MMNeat7extView（继承 NeatTextView，直接继承 View，
 * 不是 TextView），文字颜色要走它的 setTextColor(int) + 内部 getWrappedTextView() 的 TextView 一起设。
 * 方向用「气泡到左右屏幕边缘的距离」判断（右侧近=发出，左侧近=接收，居中系统提示不处理）。
 */
object BubbleStyler {
    private const val TAG = "YuTheme"
    private const val PENDING = -1
    private val wrappedMethodCache = ConcurrentHashMap<Class<*>, Any>()
    private val setColorMethodCache = ConcurrentHashMap<Class<*>, Any>()

    fun intercept(view: View, incoming: Drawable?): Drawable? {
        val session = ThemeEngine.session ?: return null
        if (incoming == null || incoming is BubbleDrawable) return null
        val dName = incoming.javaClass.name
        val vName = view.javaClass.name
        val neat = isNeatLike(view)
        val looksLikeBubble = dName.contains("Bubble", ignoreCase = true) ||
            (neat && incoming !is ColorDrawable && incoming !is android.graphics.drawable.GradientDrawable)
        if (!looksLikeBubble) return null
        val outgoing = resolveDirection(view)
        if (outgoing == null) {
            markPending(view)
            return null
        }
        return apply(view, outgoing, session)
    }

    private fun apply(view: View, outgoing: Boolean, session: ThemeSession): Drawable {
        val tag = if (outgoing) 1 else 0
        view.setTag(Tags.BUBBLE, tag)
        val color = if (outgoing) session.bubbleOutText else session.bubbleInText
        applyTextColor(view, color)
        return BubbleDrawable(session, outgoing)
    }

    fun applyTextColor(view: View, color: Int) {
        ViewHooks.runWithoutTextHook {
            val wrapped = wrappedTextView(view)
            if (wrapped != null) {
                try {
                    wrapped.setTextColor(color)
                } catch (_: Throwable) {
                }
                wrapped.setTag(Tags.BUBBLE, view.getTag(Tags.BUBBLE))
                wrapped.invalidate()
            }
            if (isNeatLike(view)) {
                val m = setColorMethod(view.javaClass)
                if (m != null) {
                    try {
                        m.invoke(view, color)
                    } catch (_: Throwable) {
                    }
                }
            }
            view.invalidate()
        }
    }

    private fun markPending(view: View) {
        val cur = view.getTag(Tags.BUBBLE)
        if (cur == PENDING) return
        view.setTag(Tags.BUBBLE, PENDING)
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                if (v.width <= 0 || v.height <= 0) return
                if (v.getTag(Tags.BUBBLE) != PENDING) {
                    v.removeOnLayoutChangeListener(this)
                    return
                }
                val bg = v.background
                if (bg is BubbleDrawable) {
                    v.removeOnLayoutChangeListener(this)
                    return
                }
                val session = ThemeEngine.session ?: return
                val dir = resolveDirection(v) ?: return
                v.removeOnLayoutChangeListener(this)
                v.background = apply(v, dir, session)
            }
        })
    }

    fun onAttached(view: View) {
        if (view.getTag(Tags.BUBBLE) != PENDING) return
        if (view.width <= 0) return
        val bg = view.background
        if (bg == null || bg is BubbleDrawable) return
        val session = ThemeEngine.session ?: return
        val dir = resolveDirection(view) ?: return
        view.background = apply(view, dir, session)
    }

    /** TextView.setTextColor Hook 用：带气泡 tag 的 TextView（被包裹的文本视图）强制主题色。 */
    fun forcedTextColor(tv: TextView): Int? {
        val tag = tv.getTag(Tags.BUBBLE) as? Int ?: return null
        val session = ThemeEngine.session ?: return null
        return when (tag) {
            1 -> session.bubbleOutText
            0 -> session.bubbleInText
            else -> null
        }
    }

    /** NeatTextView.setTextColor Hook 用：气泡本体被微信改色时拉回主题色。 */
    fun forcedOwnerColor(view: View, currentColor: Int?): Int? {
        if (!isNeatLike(view)) return null
        val tag = view.getTag(Tags.BUBBLE) as? Int ?: return null
        val session = ThemeEngine.session ?: return null
        return when (tag) {
            1 -> session.bubbleOutText
            0 -> session.bubbleInText
            else -> null
        }
    }

    fun isNeatLike(view: View): Boolean {
        val n = view.javaClass.name
        if (n.contains("NeatTextView") || n.contains("Neat7extView")) return true
        var c: Class<*>? = view.javaClass.superclass
        var d = 0
        while (c != null && c != View::class.java && d < 6) {
            val cn = c.name
            if (cn.contains("NeatTextView") || cn.contains("Neat7extView")) return true
            c = c.superclass
            d++
        }
        return false
    }

    private fun wrappedTextView(view: View): TextView? {
        if (view is TextView) return view
        val cached = wrappedMethodCache[view.javaClass]
        val m: Method? = if (cached != null) {
            cached as? Method
        } else {
            val found = findMethod(view.javaClass, "getWrappedTextView")
            wrappedMethodCache[view.javaClass] = found ?: NOT_FOUND
            found
        }
        if (m != null) {
            try {
                val r = m.invoke(view)
                if (r is TextView) return r
            } catch (_: Throwable) {
            }
        }
        // 兜底：NeatTextView 的字段 f 是内部 TextView
        var c: Class<*>? = view.javaClass
        while (c != null && c != View::class.java) {
            try {
                val f = c.getDeclaredField("f")
                f.isAccessible = true
                val r = f.get(view)
                if (r is TextView) return r
            } catch (_: Throwable) {
            }
            c = c.superclass
        }
        return null
    }

    private fun setColorMethod(cls: Class<*>): Method? {
        val cached = setColorMethodCache[cls]
        if (cached != null) return cached as? Method
        val m = findMethod(cls, "setTextColor", Int::class.javaPrimitiveType!!)
        setColorMethodCache[cls] = m ?: NOT_FOUND
        return m
    }

    private fun findMethod(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            try {
                val m = c.getDeclaredMethod(name, *params)
                m.isAccessible = true
                return m
            } catch (_: Throwable) {
            }
            c = c.superclass
        }
        return null
    }

    private fun resolveDirection(view: View): Boolean? {
        val root = view.rootView
        val rw = root.width
        val vw = view.width
        if (rw <= 0 || vw <= 0) return null
        // 用父容器布局坐标判断左右（getLocationOnScreen 会被微信的 translationX 动画带偏）
        var anc = view.parent as? View
        var offsetX = view.left.toFloat()
        var guard = 0
        while (anc != null && anc.width < rw * 0.6f && guard < 4) {
            offsetX += anc.left.toFloat()
            anc = anc.parent as? View
            guard++
        }
        val rowW = anc?.width?.takeIf { it > 0 } ?: rw
        if (vw >= rowW * 0.82f) return null
        val right = offsetX + vw
        val leftGap = offsetX
        val rightGap = rowW - right
        val density = view.resources.displayMetrics.density
        if (kotlin.math.abs(leftGap - rightGap) < 10f * density) return null
        return rightGap < leftGap
    }

    private val NOT_FOUND = Any()
}
