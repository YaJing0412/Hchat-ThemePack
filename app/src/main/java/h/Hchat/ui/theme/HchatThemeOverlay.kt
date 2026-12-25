package h.Hchat.ui.theme

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration

/**
 * 美化功能旧配置的「主题视图」。
 *
 * 所有美化功能都通过 `HchatStorage.preferences(context, name)` 拿 SharedPreferences，
 * 被主题接管的配置文件在这里返回一个只读覆盖层：
 *
 * - 主题包生效时，绑定表中的键读到的是主题算出来的值（跟随浅色/深色）；
 * - 用户亲手改过的键（原始值 ≠ 本主题启用时的基线）优先于主题，直接透传旧配置；
 * - 写入（`edit()`）永远落到旧配置本身，**主题值不写入旧键**，换主题/恢复默认即可还原；
 * - 未绑定、未在 `legacy` 段里声明的键完全透传。
 */
internal object HchatThemeOverlay {

    fun wrap(context: Context, name: String, base: SharedPreferences): SharedPreferences {
        if (!HchatThemeBindings.isManaged(name)) return base
        val app = context.applicationContext ?: context
        return HchatThemeOverlayPrefs(app, name, base)
    }
}

internal class HchatThemeOverlayPrefs(
    private val context: Context,
    private val prefsName: String,
    private val base: SharedPreferences
) : SharedPreferences {

    private fun isNight(): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun effectiveValue(key: String): HchatLegacyValue? {
        val binding = HchatThemeBindings.binding(prefsName, key)
        val dark = when (binding?.appearance) {
            HchatThemeAppearance.DARK -> true
            HchatThemeAppearance.LIGHT -> false
            else -> isNight()
        }
        val theme = HchatThemeStore.current(context, dark)
        // 没有选用主题包时（内置默认）主题视图不生效，完全走旧配置
        if (theme.packId == null) return null
        val candidate: HchatLegacyValue? = if (binding != null) {
            theme.value(binding.token, binding.component)?.toLegacyValue()
        } else {
            theme.legacyValue(prefsName, key)
        }
        if (candidate == null) return null
        if (isOverridden(key)) return null
        return resolveReference(theme, candidate)
    }

    /** legacy 文本里的 `@asset:<assetKey>` 解析成已解压资源的绝对路径；资源缺失时放弃覆盖，回落旧配置。 */
    private fun resolveReference(theme: HchatTheme, value: HchatLegacyValue): HchatLegacyValue? {
        if (value !is HchatLegacyValue.Text) return value
        val raw = value.value
        if (!raw.startsWith(ASSET_REF_PREFIX)) return value
        val assetKey = raw.removePrefix(ASSET_REF_PREFIX).trim()
        val relative = theme.asset(assetKey) ?: return null
        val file = HchatThemeAssets.resolve(context, theme.packId, relative) ?: return null
        return HchatLegacyValue.Text(file.absolutePath)
    }

    /** 旧配置里这一键当前落盘的原始文本；不存在时为空串。 */
    private fun rawText(key: String): String {
        return try {
            val value = base.all[key]
            value?.toString() ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun isOverridden(key: String): Boolean {
        val raw = rawText(key)
        val baseline = HchatThemeStore.baselineOf(context, prefsName, key, raw)
        return raw != baseline
    }

    private fun toAny(value: HchatLegacyValue): Any = when (value) {
        is HchatLegacyValue.Num -> value.value
        is HchatLegacyValue.Flag -> value.value
        is HchatLegacyValue.Text -> value.value
    }

    override fun getAll(): MutableMap<String, *> {
        val out = HashMap<String, Any?>(base.all)
        for (key in HchatThemeBindings.bindingKeys(prefsName)) {
            val value = effectiveValue(key) ?: continue
            out[key] = toAny(value)
        }
        for (key in base.all.keys) {
            if (out[key] != null && out[key] != base.all[key]) continue
            val value = effectiveValue(key) ?: continue
            out[key] = toAny(value)
        }
        return out
    }

    override fun getString(key: String?, defValue: String?): String? {
        if (key == null) return defValue
        val value = effectiveValue(key) ?: return base.getString(key, defValue)
        return value.asText()
    }

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        if (key == null) return defValues
        if (effectiveValue(key) != null) return defValues
        return base.getStringSet(key, defValues)
    }

    override fun getInt(key: String?, defValue: Int): Int {
        if (key == null) return defValue
        val value = effectiveValue(key) ?: return base.getInt(key, defValue)
        return value.asInt() ?: base.getInt(key, defValue)
    }

    override fun getLong(key: String?, defValue: Long): Long {
        if (key == null) return defValue
        val value = effectiveValue(key) ?: return base.getLong(key, defValue)
        return value.asInt()?.toLong() ?: base.getLong(key, defValue)
    }

    override fun getFloat(key: String?, defValue: Float): Float {
        if (key == null) return defValue
        val value = effectiveValue(key) ?: return base.getFloat(key, defValue)
        return value.asInt()?.toFloat() ?: base.getFloat(key, defValue)
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        if (key == null) return defValue
        val value = effectiveValue(key) ?: return base.getBoolean(key, defValue)
        return value.asBoolean() ?: base.getBoolean(key, defValue)
    }

    override fun contains(key: String?): Boolean {
        if (key == null) return false
        if (effectiveValue(key) != null) return true
        return base.contains(key)
    }

    override fun edit(): SharedPreferences.Editor = base.edit()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        base.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        base.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private companion object {
        const val ASSET_REF_PREFIX = "@asset:"
    }
}