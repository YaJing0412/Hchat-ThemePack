package com.yutheme.core

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import com.yutheme.bridge.BridgeProtocol
import com.yutheme.bridge.ConfigClient
import com.yutheme.theme.Theme
import com.yutheme.theme.ThemePack
import com.yutheme.theme.ThemeSession
import com.yutheme.theme.VisionGlassBuiltin
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 主题引擎（微信进程内）：
 *  - 加载主题包 → 生成不可变 [ThemeSession]（token + 解码后的壁纸）
 *  - 注册全局 View Hook（背景/文字色/attach/layout）+ Activity 生命周期
 *  - 监听模块 App 的配置变化，主题热切换
 */
object ThemeEngine {
    const val TAG = "YuTheme"

    @Volatile
    var session: ThemeSession? = null
        private set

    @Volatile
    var started: Boolean = false
        private set

    @Volatile
    var config: ConfigClient.Config = ConfigClient.Config(true, BridgeProtocol.BUILTIN_THEME_ID)
        private set

    private var app: Application? = null
    private var classLoader: ClassLoader? = null
    private val version = AtomicInteger(0)
    private val packCache = ConcurrentHashMap<String, Theme>()
    private var pendingThemeId: String? = null

    fun isActive(): Boolean = session != null

    fun start(app: Application, classLoader: ClassLoader) {
        if (started) return
        started = true
        this.app = app
        this.classLoader = classLoader
        Log.i(TAG, "start pkg=${app.packageName} theme=${config.themeId} enabled=${config.enabled}")

        // 1. 内置 VisionGlass 同步加载，保证第一帧就有主题（不依赖模块 App 进程）
        val builtin = packCache.getOrPut(BridgeProtocol.BUILTIN_THEME_ID) {
            ThemePack.parse(VisionGlassBuiltin.zipBytes())?.toTheme() ?: Theme(null)
        }
        if (config.enabled) setSession(builtin)

        // 2. 全局 View Hook + 页面装饰器
        ViewHooks.install(classLoader)
        PageDecorator.install(app)

        // 3. 生命周期
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) {
                PageDecorator.onActivityResumed(activity)
                // 每次回到微信前台都轻量对一次配置（模块 App 里可能刚改过）
                ConfigClient.refreshConfig(activity.applicationContext ?: app)
            }

            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                PageDecorator.onActivityDestroyed(activity)
            }
        })

        // 3.5 调试：广播触发一次完整视图树 dump（本地排查用）
        try {
            app.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                    if (i?.action == "com.yutheme.action.PROBE") {
                        PageDecorator.probe(i.getIntExtra("step", -1), i.getIntExtra("y", 110))
                    } else {
                        PageDecorator.dumpAllNow()
                    }
                }
            }, android.content.IntentFilter().apply {
                    addAction("com.yutheme.action.DEBUG_DUMP")
                    addAction("com.yutheme.action.PROBE")
                }, android.content.Context.RECEIVER_EXPORTED)
        } catch (_: Throwable) {
        }

        // 4. 配置桥（模块 App → 微信进程）
        ConfigClient.start(app, object : ConfigClient.Listener {
            override fun onConfig(config: ConfigClient.Config) {
                applyConfig(config)
            }

            override fun onThemeZip(themeId: String, bytes: ByteArray?) {
                onThemeBytes(themeId, bytes)
            }
        })
    }

    private fun applyConfig(newConfig: ConfigClient.Config) {
        config = newConfig
        if (!newConfig.enabled) {
            Log.i(TAG, "theme disabled by config")
            session = null
            pendingThemeId = null
            PageDecorator.onThemeChanged()
            return
        }
        val id = newConfig.themeId
        val cached = packCache[id]
        if (cached != null) {
            setSession(cached)
            return
        }
        if (id == BridgeProtocol.BUILTIN_THEME_ID) {
            val builtin = packCache.getOrPut(BridgeProtocol.BUILTIN_THEME_ID) {
                ThemePack.parse(VisionGlassBuiltin.zipBytes())?.toTheme() ?: Theme(null)
            }
            setSession(builtin)
            return
        }
        // 导入主题：向模块 App 要 zip（异步，到达前保留当前主题）
        pendingThemeId = id
        Log.i(TAG, "request theme zip for $id")
        app?.let { ConfigClient.requestThemeZip(it, id) }
    }

    private fun onThemeBytes(themeId: String, bytes: ByteArray?) {
        if (pendingThemeId != null && pendingThemeId != themeId) return
        if (bytes == null || bytes.isEmpty()) {
            Log.w(TAG, "theme zip empty for $themeId, fallback to builtin")
            pendingThemeId = null
            if (config.enabled && config.themeId == themeId) {
                val builtin = packCache.getOrPut(BridgeProtocol.BUILTIN_THEME_ID) { Theme(null) }
                setSession(builtin)
            }
            return
        }
        val parsed = ThemePack.parse(bytes)?.toTheme()
        if (parsed == null) {
            Log.w(TAG, "theme zip invalid: $themeId")
            pendingThemeId = null
            return
        }
        packCache[themeId] = parsed
        pendingThemeId = null
        if (config.enabled && config.themeId == themeId) {
            setSession(parsed)
        }
    }

    private fun setSession(theme: Theme) {
        val app = app ?: return
        val density = app.resources.displayMetrics.density
        val bmp = ThemeSession.decodeBackground(theme.backgroundBytes(), density)
        val s = ThemeSession(theme, bmp, density, version.incrementAndGet())
        session = s
        Log.i(TAG, "session applied: theme=${theme.id} bg=${bmp?.width}x${bmp?.height} v=${s.version}")
        PageDecorator.onThemeChanged()
    }

}
