package h.Hchat.ui.theme

internal enum class HchatThemeAppearance(val wire: String) {
    LIGHT("light"),
    DARK("dark"),
    BOTH("both");

    val isDark: Boolean
        get() = this == DARK

    companion object {
        fun fromWire(value: String): HchatThemeAppearance? {
            for (item in HchatThemeAppearance.entries) {
                if (item.wire == value) return item
            }
            return null
        }
    }
}

internal data class HchatSceneOverlay(
    val tokens: Map<String, HchatTokenValue> = emptyMap(),
    val components: Map<String, Map<String, HchatTokenValue>> = emptyMap()
)

internal data class HchatThemePack(
    val id: String,
    val name: String,
    val version: String,
    val appearance: HchatThemeAppearance,
    val extendsId: String?,
    val description: String,
    val tokens: Map<String, HchatTokenValue>,
    val components: Map<String, Map<String, HchatTokenValue>>,
    val scenes: Map<String, HchatSceneOverlay>,
    val variants: Map<HchatThemeAppearance, Map<String, HchatTokenValue>>,
    val pendingCalibration: List<String>,
    val legacy: Map<String, Map<String, HchatLegacyValue>> = emptyMap(),
    val assets: Map<String, String> = emptyMap()
)

internal data class HchatThemeReport(
    val ok: Boolean,
    val fatal: List<String>,
    val warnings: List<String>
)

internal data class HchatThemeParseResult(
    val pack: HchatThemePack?,
    val report: HchatThemeReport
)