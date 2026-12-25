package h.Hchat.ui.theme

internal sealed class HchatTokenValue {
    data class ColorValue(val argb: Int) : HchatTokenValue()
    data class NumberValue(val value: Float) : HchatTokenValue()
    data class FlagValue(val value: Boolean) : HchatTokenValue()
}

internal enum class HchatTokenKind {
    COLOR,
    INT,
    FLOAT,
    BOOL
}

internal data class HchatTokenSpec(
    val name: String,
    val kind: HchatTokenKind,
    val min: Float,
    val max: Float,
    val lightDefault: HchatTokenValue,
    val darkDefault: HchatTokenValue
)

internal fun parseHchatHexColor(raw: String): Int {
    val hex = raw.removePrefix("#")
    return when (hex.length) {
        6 -> (0xFF000000L or hex.toLong(16)).toInt()
        8 -> hex.toLong(16).toInt()
        else -> throw IllegalArgumentException("非法颜色: $raw")
    }
}