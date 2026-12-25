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

/** 旧美化 prefs 里可以直接落盘的值（数值 / 布尔 / 字符串）。 */
internal sealed class HchatLegacyValue {
    data class Num(val value: Int) : HchatLegacyValue()
    data class Flag(val value: Boolean) : HchatLegacyValue()
    data class Text(val value: String) : HchatLegacyValue()

    fun asInt(): Int? = when (this) {
        is Num -> value
        is Flag -> if (value) 1 else 0
        is Text -> value.trim().toIntOrNull()
    }

    fun asBoolean(): Boolean? = when (this) {
        is Flag -> value
        is Num -> value != 0
        is Text -> value.trim().toBooleanStrictOrNull()
    }

    fun asText(): String = when (this) {
        is Num -> value.toString()
        is Flag -> value.toString()
        is Text -> value
    }
}

internal fun formatHchatHexColor(argb: Int): String {
    val alpha = (argb ushr 24) and 0xFF
    val rgb = argb and 0xFFFFFF
    return if (alpha == 0xFF) {
        "#" + "%06X".format(rgb)
    } else {
        "#" + "%08X".format(argb)
    }
}
