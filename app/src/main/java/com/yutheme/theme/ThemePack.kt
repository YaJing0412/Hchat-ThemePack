package com.yutheme.theme

import android.graphics.Color
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * 主题包（.hctheme.zip）：根目录 theme.json + assets/ 资源。
 *
 * 沿用旧主题包的 JSON 结构（format=HchatTheme, schemaVersion=1, tokens/components/legacy/assets），
 * 新引擎只读取自己需要的 token 与背景资源，解析宽松、缺失项统一回落到 [ThemeDefaults]。
 */
class ThemePack(
    val id: String,
    val name: String,
    val version: String,
    val appearance: String,
    val description: String,
    val author: String,
    val rawTokens: Map<String, Any>,
    val assetIndex: Map<String, String>,
    val files: Map<String, ByteArray>
) {
    /** 主题包 assets 里声明的聊天背景图（theme.json assets.chatBackground，默认 backgrounds/chat_bg.jpg）。 */
    fun backgroundBytes(): ByteArray? {
        val rel = assetIndex["chatBackground"]?.takeIf { it.isNotBlank() }
            ?: "backgrounds/chat_bg.jpg"
        val clean = rel.removePrefix("assets/").trimStart('/')
        files[clean]?.let { return it }
        // 兜底：任意一张背景图
        for ((k, v) in files) {
            if (k.contains("background", true) || k.endsWith(".jpg", true) || k.endsWith(".webp", true)) return v
        }
        return null
    }

    fun toTheme(): Theme = Theme(this)

    companion object {
        private const val MAX_THEME_JSON = 512 * 1024
        private const val MAX_TOTAL_ASSET = 16 * 1024 * 1024
        private const val MAX_SINGLE_ASSET = 8 * 1024 * 1024

        fun parse(bytes: ByteArray): ThemePack? {
            return try {
                var jsonBytes: ByteArray? = null
                val files = LinkedHashMap<String, ByteArray>()
                var total = 0
                ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val name = entry.name.replace('\\', '/').trimStart('/')
                        when {
                            name == "theme.json" -> {
                                jsonBytes = readLimited(zip, MAX_THEME_JSON)
                            }
                            name.startsWith("assets/") -> {
                                val rel = name.removePrefix("assets/")
                                if (rel.isEmpty() || rel.contains("..") || rel.startsWith("/")) continue
                                val data = readLimited(zip, MAX_SINGLE_ASSET) ?: continue
                                total += data.size
                                if (total > MAX_TOTAL_ASSET) return null
                                files[rel] = data
                            }
                        }
                    }
                }
                val json = jsonBytes ?: return null
                val obj = JSONObject(String(json, Charsets.UTF_8))
                val format = obj.optString("format", "")
                if (format != "HchatTheme") return null
                val id = obj.optString("id", "").trim()
                if (id.isEmpty()) return null

                val tokens = LinkedHashMap<String, Any>()
                obj.optJSONObject("tokens")?.let { t ->
                    val keys = t.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = t.opt(k) ?: continue
                        if (v is String || v is Number || v is Boolean) tokens[k] = v
                    }
                }
                val assetIndex = LinkedHashMap<String, String>()
                obj.optJSONObject("assets")?.let { a ->
                    val keys = a.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = a.optString(k, "")
                        if (v.isNotEmpty()) assetIndex[k] = v
                    }
                }
                ThemePack(
                    id = id,
                    name = obj.optString("name", id),
                    version = obj.optString("version", "0"),
                    appearance = obj.optString("appearance", "light"),
                    description = obj.optString("description", ""),
                    author = obj.optString("author", ""),
                    rawTokens = tokens,
                    assetIndex = assetIndex,
                    files = files
                )
            } catch (_: Throwable) {
                null
            }
        }

        private fun readLimited(input: ZipInputStream, limit: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}

/** 解析后的主题：token 读取（颜色/数值/开关），缺失统一回落默认值。 */
class Theme(val pack: ThemePack?) {

    val id: String get() = pack?.id ?: "visionglass"
    val name: String get() = pack?.name ?: "VisionGlass"
    val version: String get() = pack?.version ?: "0"
    val description: String get() = pack?.description ?: ""

    fun color(token: String, default: Int): Int {
        val raw = pack?.rawTokens?.get(token) ?: return default
        return parseColor(raw) ?: default
    }

    fun number(token: String, default: Float): Float {
        val raw = pack?.rawTokens?.get(token) ?: return default
        return when (raw) {
            is Number -> raw.toFloat()
            is String -> raw.trim().toFloatOrNull() ?: default
            is Boolean -> if (raw) 1f else 0f
            else -> default
        }
    }

    fun dp(token: String, default: Float): Float = number(token, default)

    fun flag(token: String, default: Boolean): Boolean {
        val raw = pack?.rawTokens?.get(token) ?: return default
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> when (raw.trim().lowercase()) {
                "true", "1", "yes", "on" -> true
                "false", "0", "no", "off" -> false
                else -> default
            }
            else -> default
        }
    }

    fun backgroundBytes(): ByteArray? = pack?.backgroundBytes()

    companion object {
        fun parseColor(raw: Any?): Int? {
            if (raw == null) return null
            if (raw is Number) {
                val v = raw.toLong()
                return if (v <= 0xFFFFFFL) (0xFF000000L or v).toInt() else v.toInt()
            }
            val s = raw.toString().trim().removePrefix("#")
            return try {
                when (s.length) {
                    3 -> {
                        val r = s[0].digitToInt(16) * 17
                        val g = s[1].digitToInt(16) * 17
                        val b = s[2].digitToInt(16) * 17
                        Color.rgb(r, g, b)
                    }
                    4 -> {
                        val a = s[0].digitToInt(16) * 17
                        val r = s[1].digitToInt(16) * 17
                        val g = s[2].digitToInt(16) * 17
                        val b = s[3].digitToInt(16) * 17
                        Color.argb(a, r, g, b)
                    }
                    6 -> (0xFF000000L or s.toLong(16)).toInt()
                    8 -> s.toLong(16).toInt()
                    else -> null
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/** 主题默认值（VisionGlass 浅色）。主题包没写的 token 都用这里。 */
object ThemeDefaults {
    const val ACCENT = 0xFF19B94D.toInt()
    const val TEXT_PRIMARY = 0xFF1C1C1E.toInt()
    const val TEXT_SECONDARY = 0x99000000.toInt()
    const val BUBBLE_IN = 0xE6FFFFFF.toInt()
    const val BUBBLE_OUT = 0xFF19B94D.toInt()
    const val BUBBLE_IN_TEXT = 0xFF1C1C1E.toInt()
    const val BUBBLE_OUT_TEXT = 0xFFFFFFFF.toInt()
    const val BACKDROP_CARD = 0x99FFFFFF.toInt()
    const val BACKDROP_BAR = 0x52FFFFFF.toInt()
    const val BACKDROP_FALLBACK = 0xFF9E968E.toInt()
    const val RIM = 0x66FFFFFF
    const val DIVIDER = 0x1F000000

    const val RADIUS_CARD = 28f
    const val RADIUS_BUBBLE = 14f
    const val RADIUS_BAR = 24f
    const val CARD_INSET = 10f
    const val CARD_GAP = 8f
    const val BUBBLE_PAD_H = 12f
    const val BUBBLE_PAD_V = 8f
    const val GLASS_BLUR = 14f
    const val WALLPAPER_BLUR = 4f
    const val ROW_MIN_HEIGHT = 24f
    const val ROW_MAX_HEIGHT = 150f
}
