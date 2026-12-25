package h.Hchat.hooks.items.chatbackground

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.theme.HchatThemeAssets
import h.Hchat.ui.theme.HchatThemeStore
import h.Hchat.utils.HLog
import java.io.File
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 聊天背景：主题包 `assets.chatBackground` 提供背景图时，把它套到聊天页的壁纸 ImageView
 * （`ChattingImageBGView` / `ChattingContent` 里铺满的 ImageView）上；没有主题背景时恢复原样。
 *
 * 纯主题驱动，不占用旧美化 prefs，不提供独立开关。
 */
class ChatBackgroundFeature : BaseFeature() {
    private var runtime: ChatBackgroundRuntime? = null

    override fun featureId(): String = ID

    override fun name(): String = "主题聊天背景"

    override fun onFeatureInstall(context: FeatureContext) {
        runtime = ChatBackgroundRuntime(context).also { it.install() }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        runtime?.destroy()
        runtime = null
    }

    companion object {
        const val ID = "chat_background"
    }
}

private class ChatBackgroundRuntime(context: FeatureContext) {

    private val appContext: Context = context.hostContext().applicationContext ?: context.hostContext()
    private val application = appContext as? Application
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class Applied(
        val originalDrawable: Drawable?,
        val originalScaleType: ImageView.ScaleType?,
        val originalBackground: Drawable?,
        val viaBackground: Boolean
    )

    private val applied = WeakHashMap<View, Applied>()
    private var currentActivity = WeakReference<Activity>(null)
    private var cachedBitmap: Bitmap? = null
    private var cachedPath: String? = null
    private var cachedModified: Long = -1L
    private var active = true

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            if (!active) return
            if (!isChatPage(activity)) return
            currentActivity = WeakReference(activity)
            scheduleApply(activity, 300L)
            scheduleApply(activity, 900L)
            scheduleApply(activity, 1600L)
        }

        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!active) return@OnSharedPreferenceChangeListener
        mainHandler.post {
            if (!active) return@post
            cachedBitmap = null
            cachedPath = null
            val activity = currentActivity.get() ?: return@post
            scheduleApply(activity, 120L)
        }
    }

    private val themePrefs: SharedPreferences
        get() = HchatStorage.preferences(appContext, HchatThemeStore.PREFS_NAME)

    fun install() {
        application?.registerActivityLifecycleCallbacks(callbacks)
        runCatching { themePrefs.registerOnSharedPreferenceChangeListener(prefsListener) }
            .onFailure { HLog.e("$TAG 注册主题监听失败：${it.message}", it) }
    }

    fun destroy() {
        active = false
        runCatching { application?.unregisterActivityLifecycleCallbacks(callbacks) }
        runCatching { themePrefs.unregisterOnSharedPreferenceChangeListener(prefsListener) }
        mainHandler.removeCallbacksAndMessages(null)
        applied.clear()
        cachedBitmap = null
    }

    private fun scheduleApply(activity: Activity, delayMs: Long) {
        mainHandler.postDelayed({
            if (!active || activity.isFinishing || activity.isDestroyed) return@postDelayed
            runCatching { applyNow(activity) }.onFailure {
                HLog.e("$TAG 应用聊天背景失败：${it.message}", it)
            }
        }, delayMs)
    }

    private fun isChatPage(activity: Activity): Boolean {
        val name = activity.javaClass.name
        return name.contains(".ui.chatting.") && !name.contains("gallery") && !name.contains("ChattingUI\$")
    }

    private fun isNight(): Boolean {
        val mode = appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun resolveBitmap(): Bitmap? {
        val theme = HchatThemeStore.current(appContext, isNight())
        val packId = theme.packId ?: return null
        val relative = theme.asset("chatBackground") ?: return null
        val file = HchatThemeAssets.resolve(appContext, packId, relative) ?: return null
        val cached = cachedBitmap
        if (cached != null && !cached.isRecycled && cachedPath == file.absolutePath && cachedModified == file.lastModified()) {
            return cached
        }
        val bitmap = decodeLimited(file) ?: return null
        cachedBitmap = bitmap
        cachedPath = file.absolutePath
        cachedModified = file.lastModified()
        return bitmap
    }

    private fun decodeLimited(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 1440 || bounds.outHeight / sample > 3200) sample *= 2
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    private fun applyNow(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        val content = findChattingContent(decor)
        val bitmap = resolveBitmap()
        if (bitmap == null) {
            restoreAll()
            return
        }
        val drawable = BitmapDrawable(appContext.resources, bitmap)
        var target: View? = null
        if (content != null) {
            target = findWallpaperImage(content)
            if (target == null) target = content
        } else {
            target = findBackgroundImageByClass(decor)
        }
        if (target == null) return
        if (target is ImageView) {
            val original = applied[target]
            if (original == null) {
                applied[target] = Applied(
                    originalDrawable = target.drawable,
                    originalScaleType = target.scaleType,
                    originalBackground = null,
                    viaBackground = false
                )
            }
            target.scaleType = ImageView.ScaleType.CENTER_CROP
            target.setImageDrawable(drawable)
        } else {
            val original = applied[target]
            if (original == null) {
                applied[target] = Applied(
                    originalDrawable = null,
                    originalScaleType = null,
                    originalBackground = target.background,
                    viaBackground = true
                )
            }
            target.background = drawable
        }
    }

    private fun restoreAll() {
        val iterator = applied.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val view = entry.key
            val state = entry.value
            if (!state.viaBackground && view is ImageView) {
                view.setImageDrawable(state.originalDrawable)
                if (state.originalScaleType != null) view.scaleType = state.originalScaleType
            } else if (state.viaBackground) {
                view.background = state.originalBackground
            }
            iterator.remove()
        }
    }

    private fun findChattingContent(root: View): ViewGroup? {
        if (root is ViewGroup) {
            val name = root.javaClass.name
            if (name.endsWith("ChattingContent")) return root
            for (i in 0 until root.childCount) {
                val found = findChattingContent(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun findWallpaperImage(content: ViewGroup): ImageView? {
        val candidates = ArrayList<ImageView>()
        collectImageViews(content, candidates)
        // 1) 类名含 ChattingImageBG 的专用壁纸层
        candidates.firstOrNull { it.javaClass.simpleName.contains("ChattingImageBG") }?.let { return it }
        // 2) 铺满 ChattingContent 的大 ImageView
        val width = content.width
        val height = content.height
        if (width > 0 && height > 0) {
            candidates.firstOrNull { it.width >= width * 0.8f && it.height >= height * 0.6f }?.let { return it }
        }
        return null
    }

    private fun collectImageViews(root: View, out: MutableList<ImageView>) {
        if (root is ImageView) out += root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) collectImageViews(root.getChildAt(i), out)
        }
    }

    private fun findBackgroundImageByClass(root: View): ImageView? {
        if (root is ImageView && root.javaClass.name.contains("ChattingImageBG")) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findBackgroundImageByClass(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private companion object {
        const val TAG = "[Hchat:ChatBackground]"
    }
}
