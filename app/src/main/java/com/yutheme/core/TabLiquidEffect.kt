package com.yutheme.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * 底栏切页液滴动效（对标 Figma Motion 预览）：
 *  1. 新选中 Tab 的主题色水滴从旧 Tab 沿弧线飞向新 Tab，带彗尾小水珠；
 *  2. 水滴滴落后在落点爆开半调点阵（扩散小圆 + 描边圆环）。
 *
 * 全部自绘（Paint/Path + 时间函数），不依赖属性动画框架；由宿主视图每帧 `postOnAnimation` 驱动重绘。
 */
class TabLiquidEffect(
    private val startX: Float,
    private val startY: Float,
    private val endX: Float,
    private val endY: Float,
    accentColor: Int,
    private val density: Float,
    arcLiftPx: Float,
    private val startAt: Long = SystemClock.uptimeMillis()
) {
    companion object {
        /** 飞行时长（ms）。 */
        const val FLIGHT_MS = 340f
        /** 落点爆开时长（ms）。 */
        const val SPLASH_MS = 460f
        const val TOTAL_MS = FLIGHT_MS + SPLASH_MS
        private const val TRAIL_COUNT = 7
        private const val PARTICLE_COUNT = 26

        private fun blend(base: Int, over: Int, amount: Float): Int {
            val a = amount.coerceIn(0f, 1f)
            val r = (Color.red(base) * (1f - a) + Color.red(over) * a).toInt()
            val g = (Color.green(base) * (1f - a) + Color.green(over) * a).toInt()
            val b = (Color.blue(base) * (1f - a) + Color.blue(over) * a).toInt()
            return (Color.alpha(base) shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun fade(color: Int, factor: Float): Int {
            val alpha = (Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            return (alpha shl 24) or (color and 0x00FFFFFF)
        }
    }

    private val accent = accentColor
    private val light = blend(accentColor, Color.WHITE, 0.45f)
    private val deep = blend(accentColor, Color.BLACK, 0.16f)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tailPath = Path()
    private val tmp = FloatArray(2)

    /** 二次贝塞尔控制点：抬到半空中，中段峰值约 arcLiftPx。 */
    private val ctrlX = (startX + endX) * 0.5f
    private val ctrlY = (startY + endY) * 0.5f - arcLiftPx * 2f

    private val gravity = 13f * density
    private val dotBase = 5.6f * density

    // 半调点阵：预生成（固定随机种子，保证每次形态一致）
    private val rnd = Random(0x5A17)
    private val angles = FloatArray(PARTICLE_COUNT)
    private val speeds = FloatArray(PARTICLE_COUNT)
    private val sizes = FloatArray(PARTICLE_COUNT)
    private val tints = IntArray(PARTICLE_COUNT)

    init {
        val twoPi = 2f * PI.toFloat()
        for (i in 0 until PARTICLE_COUNT) {
            angles[i] = (i.toFloat() / PARTICLE_COUNT) * twoPi + (rnd.nextFloat() - 0.5f) * 0.4f
            speeds[i] = (13f + rnd.nextFloat() * 17f) * density
            sizes[i] = (1.35f + rnd.nextFloat() * 2.15f) * density
            tints[i] = when (i % 3) {
                0 -> accent
                1 -> light
                else -> deep
            }
        }
    }

    fun isDone(now: Long): Boolean = now - startAt >= TOTAL_MS.toLong()

    /** 在底栏坐标系里绘制当前帧。 */
    fun draw(canvas: Canvas, now: Long) {
        val elapsed = (now - startAt).toFloat()
        if (elapsed < 0f || elapsed >= TOTAL_MS) return
        if (elapsed < FLIGHT_MS) drawFlight(canvas, elapsed / FLIGHT_MS)
        val splashT = (elapsed - (FLIGHT_MS - 22f)) / SPLASH_MS
        if (splashT > 0f) drawSplash(canvas, splashT.coerceIn(0f, 1f))
    }

    private fun posAt(t: Float, out: FloatArray) {
        val u = 1f - t
        out[0] = u * u * startX + 2f * u * t * ctrlX + t * t * endX
        out[1] = u * u * startY + 2f * u * t * ctrlY + t * t * endY
    }

    private fun drawFlight(canvas: Canvas, rawT: Float) {
        val t = rawT.coerceIn(0f, 1f)
        val e = t * t * (3f - 2f * t) // smoothstep：先快后缓，落点自然收住

        // 彗尾小水珠：沿同一弧线取过去时刻的位置，越靠后越小越淡
        for (k in TRAIL_COUNT downTo 1) {
            val tk = e - k * 0.043f
            if (tk <= 0f) continue
            posAt(tk, tmp)
            val swell = 0.80f + 0.42f * sin(PI.toFloat() * tk)
            val r = dotBase * (0.50f - k * 0.045f).coerceAtLeast(0.11f) * swell
            if (r <= 0.2f * density) continue
            fillPaint.color = fade(light, 1f - k / (TRAIL_COUNT + 1f) * 0.82f)
            canvas.drawCircle(tmp[0], tmp[1], r, fillPaint)
        }

        // 水滴本体：圆头 + 沿速度反方向的收尖尾巴
        posAt(e, tmp)
        val hx = tmp[0]
        val hy = tmp[1]
        val headR = dotBase * (0.80f + 0.62f * sin(PI.toFloat() * t))
        var vx = 2f * (1f - e) * (ctrlX - startX) + 2f * e * (endX - ctrlX)
        var vy = 2f * (1f - e) * (ctrlY - startY) + 2f * e * (endY - ctrlY)
        val vl = hypot(vx, vy)
        if (vl < 1e-3f) {
            vx = 1f; vy = 0f
        } else {
            vx /= vl; vy /= vl
        }
        val nx = -vy
        val ny = vx
        val tailLen = headR * (2.15f - 0.95f * t)
        val tipX = hx - vx * tailLen
        val tipY = hy - vy * tailLen
        val shoulder = headR * 0.94f
        val sideX = hx - vx * headR * 0.62f
        val sideY = hy - vy * headR * 0.62f
        tailPath.reset()
        tailPath.moveTo(hx + nx * shoulder, hy + ny * shoulder)
        tailPath.quadTo(sideX + nx * headR * 0.58f, sideY + ny * headR * 0.58f, tipX, tipY)
        tailPath.quadTo(sideX - nx * headR * 0.58f, sideY - ny * headR * 0.58f, hx - nx * shoulder, hy - ny * shoulder)
        tailPath.close()
        fillPaint.color = accent
        canvas.drawPath(tailPath, fillPaint)
        canvas.drawCircle(hx, hy, headR, fillPaint)
        // 高光点，让水滴有玻璃质感
        fillPaint.color = fade(Color.WHITE, 0.44f)
        canvas.drawCircle(hx - headR * 0.28f, hy - headR * 0.30f, headR * 0.32f, fillPaint)
    }

    private fun drawSplash(canvas: Canvas, q: Float) {
        val ease = 1f - (1f - q) * (1f - q) * (1f - q) // ease-out cubic
        val remain = (1f - q).coerceIn(0f, 1f)

        // 扩散圆环
        val ringR = (8f + 27f * ease) * density
        strokePaint.strokeWidth = (2.1f * remain + 0.5f) * density
        strokePaint.color = fade(accent, 0.52f * remain * remain)
        canvas.drawCircle(endX, endY, ringR, strokePaint)

        // 半调点阵：径向飞散、渐小渐淡、轻微下坠
        for (i in 0 until PARTICLE_COUNT) {
            val r = sizes[i] * (1f - 0.74f * q)
            if (r < 0.35f * density) continue
            val dist = speeds[i] * ease
            val px = endX + cos(angles[i]) * dist
            val py = endY + sin(angles[i]) * dist * 0.88f + gravity * q * q
            fillPaint.color = fade(tints[i], remain * remain)
            canvas.drawCircle(px, py, r, fillPaint)
        }
    }
}
