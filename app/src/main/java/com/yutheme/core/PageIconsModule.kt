package com.yutheme.core

import android.app.Activity
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.yutheme.theme.IconKeys
import com.yutheme.theme.ThemeSession
import java.util.concurrent.ConcurrentHashMap

/**
 * 通讯录 / 发现 / 我 页面列表图标主题化：
 *  - 按行内可见标签文案（[IconKeys.pageKeyForLabel]）语义匹配，不依赖混淆类名/资源 id；
 *  - 通讯录行（MaskLayout 内 ImageView 108x108）与发现/我页行（MMImageView 65x65）统一处理：
 *    主题包 `assets.pageIcons`（或约定 `assets/icons/page_<key>.png`）有对应位图时，
 *    替换为 [AssetIconDrawable]（清掉原生 tint）；没配图时保留原生图标不动；
 *  - 由 GuardRegistry 慢路径（160ms，内部再节流 400ms）在首页非聊天态巡检补刷；
 *    被替换的 ImageView 登记 KIND_PAGE_ICON，回收复用/刷回原生时自动重挂；
 *  - 关闭总开关时由 ViewStateBackup 还原原始 drawable / tint / colorFilter。
 */
object PageIconsModule {
    private const val TAG = "YuTheme"
    private const val SCAN_INTERVAL_MS = 400L
    private const val MAX_LABEL_LEN = 8

    private var lastScanAt = 0L
    private val logged = ConcurrentHashMap<String, Boolean>()

    /** 慢路径巡检入口：扫描当前可见页面的行文案，命中 key 且有主题位图则替换图标。 */
    fun sync(act: Activity, decor: ViewGroup, session: ThemeSession, force: Boolean = false) {
        if (!ThemeEngine.isActive()) return
        if (session.pageIcons.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastScanAt < SCAN_INTERVAL_MS) return
        lastScanAt = now

        val labels = ArrayList<TextView>(64)
        try {
            collectCandidateLabels(decor, labels, 0)
            for (tv in labels) {
                val txt = tv.text?.toString()?.trim() ?: continue
                if (txt.isEmpty() || txt.length > MAX_LABEL_LEN) continue
                val key = IconKeys.pageKeyForLabel(txt) ?: continue
                val bmp = session.pageIcons[key] ?: continue
                val iv = findRowIcon(tv) ?: continue
                runCatching { applyIcon(iv, bmp, key, act, decor, session) }
                    .onFailure { Log.w(TAG, "page icon apply failed: $key ${it.message}") }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "page icon scan failed: ${t.message}")
        }
    }

    /** Guard 快路径：已登记图标被微信回收/刷回原生时，用当前主题会话重挂。 */
    fun ensureIcon(v: View, act: Activity?, session: ThemeSession) {
        val iv = v as? ImageView ?: return
        val key = iv.getTag(Tags.PAGE_ICON_KEY) as? String ?: return
        val bmp = session.pageIcons[key] ?: return
        val sk = session.styleKey + ":page:" + key
        val cur = iv.drawable
        if (cur is AssetIconDrawable && cur.styleKey == sk && cur.key == key) return
        runCatching {
            iv.imageTintList = null
            iv.colorFilter = null
            iv.setImageDrawable(AssetIconDrawable(bmp, key, sk))
            iv.invalidate()
        }
    }

    private fun applyIcon(
        iv: ImageView,
        bmp: Bitmap,
        key: String,
        act: Activity?,
        decor: ViewGroup,
        session: ThemeSession
    ) {
        val sk = session.styleKey + ":page:" + key
        val cur = iv.drawable
        if (cur is AssetIconDrawable && cur.styleKey == sk && cur.key == key) {
            iv.setTag(Tags.PAGE_ICON_KEY, key)
            GuardRegistry.register(decor, iv, GuardRegistry.KIND_PAGE_ICON)
            return
        }
        ViewStateBackup.captureImageView(iv, act)
        iv.imageTintList = null
        iv.colorFilter = null
        iv.setImageDrawable(AssetIconDrawable(bmp, key, sk))
        iv.setTag(Tags.PAGE_ICON_KEY, key)
        GuardRegistry.register(decor, iv, GuardRegistry.KIND_PAGE_ICON)
        if (logged.put(key, true) == null) {
            Log.i(TAG, "page icon themed: key=$key view=${iv.javaClass.simpleName} ${iv.width}x${iv.height} old=${cur?.javaClass?.simpleName}")
        }
    }

    /** 遍历可见节点里的短文本 TextView（深度/数量设上限，避免整树深扫开销）。 */
    private fun collectCandidateLabels(v: View, out: MutableList<TextView>, depth: Int) {
        if (depth > 34 || out.size >= 800) return
        if (v.visibility != View.VISIBLE) return
        if (v is TextView) {
            val t = v.text?.toString()?.trim()
            if (!t.isNullOrEmpty() && t.length <= MAX_LABEL_LEN) out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (c.width <= 0 || c.height <= 0) continue
                collectCandidateLabels(c, out, depth + 1)
            }
        }
    }

    /**
     * 从标签 TextView 向上找「行内图标」：逐级向上，在第一个包含尺寸合适 ImageView 的兄弟分支里取图。
     * 跳过会话列表/聊天页分支（避免会话名恰好命中关键词时误换头像）。
     */
    private fun findRowIcon(label: TextView): ImageView? {
        val labelLoc = IntArray(2)
        label.getLocationOnScreen(labelLoc)
        var branch: View = label
        var depth = 0
        while (depth < 8) {
            val parent = branch.parent as? ViewGroup ?: return null
            val pn = parent.javaClass.name
            if (pn.contains("Conversation") || pn.contains("Chatting") || pn.contains("ChattingUI")) return null
            val cands = ArrayList<ImageView>(4)
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i) ?: continue
                if (child === branch) continue
                if (isAncestor(child, label)) continue
                collectIconCandidates(child, 0, cands)
            }
            if (cands.isNotEmpty()) {
                // 行图标在标签左侧：用屏幕坐标过滤掉右侧的缩略图/预览图（如朋友圈预览头像）
                val loc = IntArray(2)
                for (c in cands) {
                    c.getLocationOnScreen(loc)
                    val cx = loc[0] + c.width / 2
                    if (cx < labelLoc[0]) return c
                }
                // 只有右侧缩略图（如朋友圈预览头像）→ 继续向上一层找左侧行图标
            }
            branch = parent
            depth++
        }
        return null
    }

    private fun isAncestor(potential: View, target: View): Boolean {
        var p = target.parent
        while (p is View) {
            if (p === potential) return true
            p = p.parent
        }
        return false
    }

    private fun collectIconCandidates(v: View, depth: Int, out: MutableList<ImageView>) {
        if (depth > 5 || out.size >= 8) return
        if (v.visibility != View.VISIBLE) return
        if (v is ImageView) {
            // 排除小红点/未读徽章等小图：只接受 48..170px 的方形图标位
            val w = if (v.width > 0) v.width else v.layoutParams?.width ?: 0
            val h = if (v.height > 0) v.height else v.layoutParams?.height ?: 0
            if (w in 48..170 && h in 48..170 && (v.drawable != null || v.javaClass.name.endsWith("MMImageView"))) {
                out.add(v)
            }
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                collectIconCandidates(c, depth + 1, out)
            }
        }
    }
}
