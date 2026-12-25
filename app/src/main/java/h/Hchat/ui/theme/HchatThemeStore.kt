package h.Hchat.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog

/**
 * 主题包选择与解析结果的进程级存储。
 *
 * - 选择持久化在 `Hchat_theme_config`（浅色/深色各一个 key），**不写任何 legacy 功能 prefs**；
 * - 状态用 Compose `mutableStateOf` 保存：Compose 侧读到即自动重组，View 侧可调 [current] 现取；
 * - prefs 变化时重新解析，解析失败回落到内置默认。
 */
internal object HchatThemeStore {

    const val PREFS_NAME = "Hchat_theme_config"
    const val KEY_PACK_LIGHT = "theme.pack.light"
    const val KEY_PACK_DARK = "theme.pack.dark"

    private const val TAG = "[Hchat:Theme]"

    private val lightTheme = mutableStateOf<HchatTheme?>(null)
    private val darkTheme = mutableStateOf<HchatTheme?>(null)
    private var appContext: Context? = null
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Synchronized
    fun ensureInit(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext ?: context
        appContext = app
        val prefs = HchatStorage.preferences(app, PREFS_NAME)
        refresh(app, prefs)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh(app, prefs) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        prefsListener = listener
    }

    fun current(context: Context, dark: Boolean): HchatTheme {
        ensureInit(context)
        val state = if (dark) darkTheme else lightTheme
        val existing = state.value
        if (existing != null) return existing
        val resolved = HchatThemeResolver.builtin(
            if (dark) HchatThemeAppearance.DARK else HchatThemeAppearance.LIGHT
        )
        state.value = resolved
        return resolved
    }

    fun selectedPackId(context: Context, dark: Boolean): String? {
        ensureInit(context)
        val app = appContext ?: context.applicationContext ?: context
        val key = if (dark) KEY_PACK_DARK else KEY_PACK_LIGHT
        return HchatStorage.preferences(app, PREFS_NAME).getString(key, null)?.takeIf { it.isNotBlank() }
    }

    fun select(context: Context, dark: Boolean, packId: String?) {
        val app = context.applicationContext ?: context
        ensureInit(app)
        val prefs = HchatStorage.preferences(app, PREFS_NAME)
        val key = if (dark) KEY_PACK_DARK else KEY_PACK_LIGHT
        val editor = prefs.edit()
        if (packId.isNullOrBlank()) editor.remove(key) else editor.putString(key, packId)
        editor.apply()
        refresh(app, prefs)
    }

    private fun refresh(app: Context, prefs: SharedPreferences) {
        val lightId = prefs.getString(KEY_PACK_LIGHT, null)
        val darkId = prefs.getString(KEY_PACK_DARK, null)
        lightTheme.value = safeResolve(app, lightId, HchatThemeAppearance.LIGHT)
        darkTheme.value = safeResolve(app, darkId, HchatThemeAppearance.DARK)
    }

    private fun safeResolve(app: Context, packId: String?, appearance: HchatThemeAppearance): HchatTheme {
        return try {
            HchatThemeRepository.resolveTheme(app, packId, appearance)
        } catch (t: Throwable) {
            HLog.e("$TAG 解析主题失败：${t.message}", t)
            HchatThemeResolver.builtin(appearance)
        }
    }
}