package com.yutheme.core

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager

/**
 * 页面接管范围判定（对标 DXWeChat 的黑名单安全排除策略）：
 *
 * 默认覆盖所有普通微信界面（首页 4 Tab、独立与内嵌聊天、联系人资料、群资料、设置、朋友圈、搜索等），
 * 避免点进二级页面时出现「透明一半、点进去变原样或黑底」的断层体验；
 * 仅严格排除高风险/沉浸媒体/安全支付类 Activity（FLAG_SECURE、相机、扫一扫、支付、小程序、网页、音视频、大图预览等）。
 */
object PageScope {

    private val EXCLUDED_KEYWORDS = arrayOf(
        "ScanUI", "Gallery", "Voip", "VoIP", "Video", "Camera", "Record", "Sight",
        "AppBrand", "WebView", "SnsBrowse", "SnsUpload", "WalletPwd", "WalletPay",
        "Cashier", "PayUI", "Remittance", "LuckyMoney", "CollectMainUI", "Offline",
        "Lens", "ImagePreview", "CropImage", "Live", "Finder", "Login", "Auth",
        "Verify", "Splash", "Permission", "Dialog", "Popup", "Float", "Game",
        "Multitask", "Media", "LiteApp"
    )

    fun isLauncher(activity: Activity?): Boolean {
        val name = activity?.javaClass?.name ?: return false
        return name == "com.tencent.mm.ui.LauncherUI"
    }

    fun isChatActivity(activity: Activity?): Boolean {
        val name = activity?.javaClass?.name ?: return false
        return name.contains(".ui.chatting.ChattingUI")
    }

    fun isSecureActivity(activity: Activity?): Boolean {
        if (activity == null) return false
        val flags = runCatching { activity.window?.attributes?.flags ?: 0 }.getOrDefault(0)
        return (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    }

    fun isSupportedActivity(activity: Activity?): Boolean {
        if (activity == null) return false
        val name = activity.javaClass.name
        if (!name.startsWith("com.tencent.mm.")) return false
        if (EXCLUDED_KEYWORDS.any { name.contains(it, ignoreCase = true) }) return false
        if (isSecureActivity(activity)) return false
        return true
    }

    /**
     * 查找当前 DecorView 中是否存在可见的内嵌聊天容器（兼容独立 ChattingUI 与 LauncherUI 内嵌 TestTimeForChatting）。
     * 注意：不再要求 loc[0] < rootW - 8，因为刚点进会话时滑入动画还在启动，必须立刻把壁纸和底栏铺上。
     */
    fun findVisibleChatHost(decor: View): ViewGroup? {
        // 微信 8.0.x 首页视图树可能存在多个 TestTimeForChatting（首个常为 0x0 GONE 空壳），
        // 必须遍历全部同类节点找到真正可见且有子视图的聊天滑层。
        val ttfcList = ArrayList<View>(3)
        collectByClassName(decor, "TestTimeForChatting", ttfcList, maxDepth = 16)
        for (item in ttfcList) {
            val vg = item as? ViewGroup ?: continue
            if (vg.visibility == View.VISIBLE && vg.childCount > 0) {
                return vg
            }
        }
        fun walk(v: View, depth: Int): ViewGroup? {
            if (depth > 20 || v.visibility != View.VISIBLE) return null
            val n = v.javaClass.name
            if (n.endsWith(".ChattingUILayout") || n.endsWith(".ChattingScrollLayout")) {
                return v as? ViewGroup
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i) ?: continue, depth + 1)?.let { return it }
                }
            }
            return null
        }
        return walk(decor, 0)
    }

    fun findFirstByClassName(root: View, suffix: String, maxDepth: Int = 24): View? {
        fun walk(v: View, depth: Int): View? {
            if (depth > maxDepth) return null
            val n = v.javaClass.name
            if (n == suffix || n.endsWith(".$suffix")) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i) ?: continue, depth + 1)?.let { return it }
                }
            }
            return null
        }
        return walk(root, 0)
    }

    fun collectByClassName(
        root: View,
        suffix: String,
        out: MutableList<View>,
        maxDepth: Int = 24
    ) {
        fun walk(v: View, depth: Int) {
            if (depth > maxDepth) return
            val n = v.javaClass.name
            if (n == suffix || n.endsWith(".$suffix")) {
                out.add(v)
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i) ?: continue, depth + 1)
                }
            }
        }
        walk(root, 0)
    }
}
