package h.Hchat.ui.theme

internal data class HchatThemeLayer(
    val tokens: Map<String, HchatTokenValue>,
    val components: Map<String, Map<String, HchatTokenValue>>,
    val scenes: Map<String, HchatSceneOverlay>,
    val variantTokens: Map<String, HchatTokenValue>
)

/**
 * 解析后的主题：按「场景+组件 → 场景 → 组件 → 变体 → 全局」逐层查找，找不到就回落到
 * [HchatTokenRegistry] 的默认值（按 appearance 选浅/深）。
 */
internal class HchatTheme(
    val packId: String?,
    val displayName: String,
    val appearance: HchatThemeAppearance,
    private val dark: Boolean,
    private val layers: List<HchatThemeLayer>
) {
    fun color(token: String, component: String? = null, scene: String? = null): Int {
        val value = lookup(token, component, scene)
        if (value is HchatTokenValue.ColorValue) return value.argb
        val fallback = HchatTokenRegistry.defaultFor(token, dark)
        return (fallback as? HchatTokenValue.ColorValue)?.argb ?: 0xFF000000.toInt()
    }

    fun dp(token: String, component: String? = null, scene: String? = null): Float {
        val value = lookup(token, component, scene)
        if (value is HchatTokenValue.NumberValue) return value.value
        val fallback = HchatTokenRegistry.defaultFor(token, dark)
        return (fallback as? HchatTokenValue.NumberValue)?.value ?: 0f
    }

    fun int(token: String, component: String? = null, scene: String? = null): Int =
        dp(token, component, scene).toInt()

    fun bool(token: String, component: String? = null, scene: String? = null): Boolean {
        val value = lookup(token, component, scene)
        if (value is HchatTokenValue.FlagValue) return value.value
        val fallback = HchatTokenRegistry.defaultFor(token, dark)
        return (fallback as? HchatTokenValue.FlagValue)?.value ?: false
    }

    private fun lookup(token: String, component: String?, scene: String?): HchatTokenValue? {
        for (layer in layers) {
            if (scene != null) {
                val overlay = layer.scenes[scene]
                if (overlay != null) {
                    if (component != null) {
                        val componentValue = overlay.components[component]?.get(token)
                        if (componentValue != null) return componentValue
                    }
                    val sceneValue = overlay.tokens[token]
                    if (sceneValue != null) return sceneValue
                }
            }
            if (component != null) {
                val componentValue = layer.components[component]?.get(token)
                if (componentValue != null) return componentValue
            }
            val variantValue = layer.variantTokens[token]
            if (variantValue != null) return variantValue
            val globalValue = layer.tokens[token]
            if (globalValue != null) return globalValue
        }
        return null
    }
}

internal object HchatThemeResolver {

    fun builtin(appearance: HchatThemeAppearance): HchatTheme {
        val dark = appearance == HchatThemeAppearance.DARK
        return HchatTheme(
            packId = null,
            displayName = "Hchat 内置默认",
            appearance = if (dark) HchatThemeAppearance.DARK else HchatThemeAppearance.LIGHT,
            dark = dark,
            layers = emptyList()
        )
    }

    /**
     * @param pack 当前主题包（第一层）
     * @param parents 由近到远的父包链（extends 链）
     * @param requested 目标外观（浅色/深色）
     */
    fun resolve(
        pack: HchatThemePack,
        parents: List<HchatThemePack>,
        requested: HchatThemeAppearance
    ): HchatTheme {
        val dark = requested == HchatThemeAppearance.DARK
        val layers = ArrayList<HchatThemeLayer>()
        layers += layerOf(pack, requested)
        for (parent in parents) layers += layerOf(parent, requested)
        return HchatTheme(
            packId = pack.id,
            displayName = pack.name,
            appearance = if (dark) HchatThemeAppearance.DARK else HchatThemeAppearance.LIGHT,
            dark = dark,
            layers = layers
        )
    }

    private fun layerOf(pack: HchatThemePack, requested: HchatThemeAppearance): HchatThemeLayer {
        val variant = when (requested) {
            HchatThemeAppearance.LIGHT -> pack.variants[HchatThemeAppearance.LIGHT]
            HchatThemeAppearance.DARK -> pack.variants[HchatThemeAppearance.DARK]
            else -> null
        } ?: emptyMap()
        return HchatThemeLayer(
            tokens = pack.tokens,
            components = pack.components,
            scenes = pack.scenes,
            variantTokens = variant
        )
    }
}