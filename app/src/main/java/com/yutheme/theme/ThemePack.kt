package com.yutheme.theme

import android.graphics.Color
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 主题包（.hctheme.zip）：根目录 theme.json + assets/ 资源。
 *
 * 沿用旧主题包的 JSON 结构（format=HchatTheme, schemaVersion=1, tokens/components/legacy/assets），
 * 新引擎只读取自己需要的 token 与背景资源，解析宽松、缺失项统一回落到 [ThemeDefaults]。
 */
/**
 * 气泡图片资产：theme.json 中 assets.bubbles.in / out，支持字符串路径或对象 { "image": "...", "insets": [l,t,r,b] }。
 * insets 为九宫格四边不拉伸区（源图像素）；缺省时按图片尺寸 25% 自动推断。
 */
class BubbleSpec(val path: String, val insets: IntArray?)

/**
 * 底栏图标资产：theme.json 中 assets.bottomBarIcons.<tab>，
 * 支持字符串路径（单图，运行时按主题色着色）或对象 { "normal": "...", "selected": "...", "tint": true }。
 */
class TabIconSpec(val normal: String?, val selected: String?, val tint: Boolean)

class ThemePack(
    val id: String,
    val name: String,
    val version: String,
    val appearance: String,
    val description: String,
    val author: String,
    val rawTokens: Map<String, Any>,
    val assetIndex: Map<String, String>,
    val files: Map<String, ByteArray>,
    val bubbleInSpec: BubbleSpec? = null,
    val bubbleOutSpec: BubbleSpec? = null,
    /** 固定 4 个位置：0 首页(微信) 1 通讯录 2 发现 3 我；缺省为 null。 */
    val tabIconSpecs: List<TabIconSpec?> = emptyList(),
    /** 加号面板图标：规范 key → 主题包内相对路径（assets/ 下）。 */
    val appPanelIconSpecs: Map<String, String> = emptyMap(),
    /** 首页右上角「+」菜单图标：规范 key → 相对路径（assets.menu.icons / menuIcons）。 */
    val menuIconSpecs: Map<String, String> = emptyMap(),
    /** 通讯录 / 发现 / 我 页面列表图标：规范 key → 相对路径（assets.pageIcons / pages.icons）。 */
    val pageIconSpecs: Map<String, String> = emptyMap()
) {
    /** 按相对路径（可带 assets/ 前缀）取资产字节。 */
    fun assetBytes(rel: String?): ByteArray? {
        if (rel.isNullOrBlank()) return null
        val clean = rel.removePrefix("assets/").trimStart('/')
        return files[clean]
    }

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
        private const val MAX_DIR_FILES = 256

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
                fromJson(json, files)
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * 热加载：直接从一个目录读取主题包（根目录 theme.json + assets/ 子树）。
         * 目录结构与 .hctheme.zip 解压后完全一致，方便编辑 theme.json 后 adb push 即时生效。
         */
        fun parseDirectory(root: File): ThemePack? {
            return try {
                val jsonFile = File(root, "theme.json")
                if (!jsonFile.isFile) return null
                val json = readFileLimited(jsonFile, MAX_THEME_JSON) ?: return null
                val files = LinkedHashMap<String, ByteArray>()
                var total = 0
                var count = 0
                val assetsDir = File(root, "assets")
                if (assetsDir.isDirectory) {
                    val stack = ArrayDeque<Pair<File, String>>()
                    stack.add(assetsDir to "")
                    while (stack.isNotEmpty() && count < MAX_DIR_FILES) {
                        val (dir, prefix) = stack.removeLast()
                        val children = dir.listFiles() ?: continue
                        for (f in children.sortedBy { it.name }) {
                            if (f.name.startsWith(".")) continue
                            val rel = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
                            if (rel.contains("..")) continue
                            if (f.isDirectory) {
                                stack.add(f to rel)
                                continue
                            }
                            if (!f.isFile) continue
                            val len = f.length()
                            if (len <= 0L || len > MAX_SINGLE_ASSET) continue
                            if (total + len > MAX_TOTAL_ASSET) break
                            val data = f.readBytes()
                            total += data.size
                            files[rel] = data
                            count++
                            if (count >= MAX_DIR_FILES) break
                        }
                    }
                }
                fromJson(json, files)
            } catch (_: Throwable) {
                null
            }
        }

        private fun fromJson(json: ByteArray, files: Map<String, ByteArray>): ThemePack? {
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
            var bubbleInSpec: BubbleSpec? = null
            var bubbleOutSpec: BubbleSpec? = null
            val tabIconSpecs: List<TabIconSpec?> = parseTabIcons(obj)
            val appPanelIconSpecs: Map<String, String> = parseAppPanelIcons(obj)
            val menuIconSpecs: Map<String, String> = parseNamedIcons(obj, "menu")
            val pageIconSpecs: Map<String, String> = parseNamedIcons(obj, "page")
            obj.optJSONObject("assets")?.let { a ->
                val keys = a.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    when (k) {
                        "bubbles" -> {
                            val b = a.optJSONObject("bubbles") ?: continue
                            bubbleInSpec = parseBubbleSpec(b, "in")
                            bubbleOutSpec = parseBubbleSpec(b, "out")
                        }
                        "bottomBarIcons" -> { /* 已在 parseTabIcons 解析 */ }
                        "appPanel", "appPanelIcons" -> { /* 已在 parseAppPanelIcons 解析 */ }
                        "menu", "menuIcons", "plusMenu", "plusMenuIcons" -> { /* 已在 parseNamedIcons 解析 */ }
                        "pages", "pageIcons" -> { /* 已在 parseNamedIcons 解析 */ }
                        "bubbleIn" -> a.optString(k, "").takeIf { it.isNotEmpty() }?.let { bubbleInSpec = BubbleSpec(it, null) }
                        "bubbleOut" -> a.optString(k, "").takeIf { it.isNotEmpty() }?.let { bubbleOutSpec = BubbleSpec(it, null) }
                        else -> {
                            val v = a.optString(k, "")
                            if (v.isNotEmpty()) assetIndex[k] = v
                        }
                    }
                }
            }
            return ThemePack(
                id = id,
                name = obj.optString("name", id),
                version = obj.optString("version", "0"),
                appearance = obj.optString("appearance", "light"),
                description = obj.optString("description", ""),
                author = obj.optString("author", ""),
                rawTokens = tokens,
                assetIndex = assetIndex,
                files = files,
                bubbleInSpec = bubbleInSpec,
                bubbleOutSpec = bubbleOutSpec,
                tabIconSpecs = tabIconSpecs,
                appPanelIconSpecs = appPanelIconSpecs,
                menuIconSpecs = menuIconSpecs,
                pageIconSpecs = pageIconSpecs
            )
        }

        /**
         * 加号面板图标：assets.appPanel.icons = { "album": "icons/panel_album.png", ... }，
         * 也接受 assets.appPanelIcons = { ... } 或数组 ["a.png","b.png",...]（按 0..N 下标）。
         */
        private fun parseAppPanelIcons(root: JSONObject): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            val assets = root.optJSONObject("assets") ?: return out
            val icons: Any = assets.optJSONObject("appPanel")?.opt("icons")
                ?: assets.opt("appPanelIcons")
                ?: return out
            if (icons is org.json.JSONObject) {
                val keys = icons.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = when (val raw = icons.opt(k)) {
                        is String -> raw
                        is JSONObject -> raw.optString("image", "")
                            .ifEmpty { raw.optString("src", "") }
                            .ifEmpty { raw.optString("path", "") }
                            .ifEmpty { raw.optString("normal", "") }
                        else -> ""
                    }
                    val key = PanelKeys.normalize(k)
                    if (v.isNotEmpty() && !v.startsWith("{") && key.isNotEmpty()) out[key] = v
                }
            } else if (icons is org.json.JSONArray) {
                for (i in 0 until icons.length()) {
                    val s = icons.optString(i, "")
                    if (s.isNotEmpty()) out[i.toString()] = s
                }
            }
            return out
        }

        /**
         * 通用命名字典图标（menu / page）：
         *  - menu：assets.menu.icons / assets.plusMenu.icons / assets.menuIcons / assets.plusMenuIcons
         *  - page：assets.pages.icons / assets.pageIcons
         * 值支持字符串路径，或对象 { "image"|"src"|"path"|"normal": "..." }。
         */
        private fun parseNamedIcons(root: JSONObject, kind: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            val assets = root.optJSONObject("assets") ?: return out
            val raw: Any? = if (kind == "menu") {
                assets.optJSONObject("menu")?.opt("icons")
                    ?: assets.optJSONObject("plusMenu")?.opt("icons")
                    ?: assets.opt("menuIcons")
                    ?: assets.opt("plusMenuIcons")
            } else {
                assets.optJSONObject("pages")?.opt("icons")
                    ?: assets.opt("pageIcons")
            }
            val obj = raw as? JSONObject ?: return out
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = when (val e = obj.opt(k)) {
                    is String -> e
                    is JSONObject -> e.optString("image", "")
                        .ifEmpty { e.optString("src", "") }
                        .ifEmpty { e.optString("path", "") }
                        .ifEmpty { e.optString("normal", "") }
                    else -> ""
                }
                val key = IconKeys.canonical(k)
                if (key.isNotEmpty() && v.isNotEmpty() && !v.startsWith("{")) out[key] = v
            }
            return out
        }

        private fun parseBubbleSpec(b: JSONObject, key: String): BubbleSpec? {
            val o = b.optJSONObject(key)
            if (o != null) {
                val img = o.optString("image", "").ifEmpty { o.optString("src", "") }.ifEmpty { o.optString("path", "") }
                if (img.isEmpty()) return null
                val arr = o.optJSONArray("insets")
                val insets = if (arr != null && arr.length() == 4) {
                    IntArray(4) { i -> arr.optInt(i, -1) }.also { v -> if (v.any { it < 0 }) return BubbleSpec(img, null) }
                } else null
                return BubbleSpec(img, insets)
            }
            val s = b.optString(key, "")
            return if (s.isNotEmpty() && !s.startsWith("{")) BubbleSpec(s, null) else null
        }

        private fun tabIndex(key: String): Int = when (key.trim().lowercase()) {
            "home", "chat", "chats", "wechat", "main", "tab0", "0" -> 0
            "contacts", "contact", "address", "addressbook", "tab1", "1" -> 1
            "discover", "find", "explore", "tab2", "2" -> 2
            "me", "mine", "profile", "user", "tab3", "3" -> 3
            else -> -1
        }

        private fun parseTabIcons(root: JSONObject): List<TabIconSpec?> {
            val out = arrayOfNulls<TabIconSpec>(4)
            val icons = root.optJSONObject("assets")?.optJSONObject("bottomBarIcons") ?: return out.toList()
            val keys = icons.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val idx = tabIndex(k)
                if (idx < 0) continue
                val o = icons.optJSONObject(k)
                if (o != null) {
                    val normal = o.optString("normal", "").ifEmpty { o.optString("icon", "") }.ifEmpty { o.optString("default", "") }
                    val selected = o.optString("selected", "").ifEmpty { o.optString("active", "") }
                    val hasTint = o.has("tint")
                    val tint = if (hasTint) o.optBoolean("tint", true) else selected.isEmpty()
                    out[idx] = TabIconSpec(normal.ifEmpty { null }, selected.ifEmpty { null }, tint)
                } else {
                    val s = icons.optString(k, "")
                    if (s.isNotEmpty() && !s.startsWith("{")) out[idx] = TabIconSpec(s, null, true)
                }
            }
            return out.toList()
        }

        private fun readFileLimited(f: File, limit: Int): ByteArray? {
            val len = f.length()
            if (len <= 0L || len > limit) return null
            return f.readBytes()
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

    fun has(token: String): Boolean = pack?.rawTokens?.containsKey(token) == true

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
    const val TEXT_SECONDARY = 0xC2000000.toInt()
    const val TEXT_TERTIARY = 0x99000000.toInt()
    const val TEXT_ON_DARK = 0xFFF5F5F7.toInt()
    const val BUBBLE_IN = 0xE6FFFFFF.toInt()
    const val BUBBLE_OUT = 0xFF19B94D.toInt()
    const val BUBBLE_IN_TEXT = 0xFF1C1C1E.toInt()
    const val BUBBLE_OUT_TEXT = 0xFFFFFFFF.toInt()
    /** 玻璃卡片：62% 白，承载深色文字 >10:1 对比度，同时透出壁纸色彩与纹理。 */
    const val BACKDROP_CARD = 0x9EFFFFFF.toInt()
    /** 顶栏：不额外叠白，只画壁纸切片 + 底衬，与页面背景完全连续（无截断感）。 */
    const val BACKDROP_BAR = 0x00FFFFFF.toInt()
    /** 全屏可读性底衬：30% 白，保留 70% 壁纸色彩，黑字在暗区仍 >4.5:1。 */
    const val BACKDROP_SCRIM = 0x4DFFFFFF.toInt()
    /** 悬浮底栏胶囊：55% 白，与胶囊外形成明显亮度差，悬浮边界清晰。 */
    const val BACKDROP_BOTTOM = 0x8CFFFFFF.toInt()
    /** 聊天输入栏：独立乳白胶囊，保证输入文字清晰。 */
    const val BACKDROP_FOOTER = 0xC4FFFFFF.toInt()
    const val BACKDROP_FALLBACK = 0xFF9E968E.toInt()
    const val RIM = 0x66FFFFFF
    const val DIVIDER = 0x1F000000

    const val RADIUS_CARD = 18f
    const val RADIUS_BUBBLE = 14f
    const val RADIUS_BAR = 28f
    const val RADIUS_INPUT = 18f
    const val INPUT_OUTLINE_COLOR = 0x66000000
    const val INPUT_OUTLINE_WIDTH = 1.5f
    const val CARD_INSET = 12f
    const val CARD_GAP = 10f
    const val BUBBLE_PAD_H = 14f
    const val BUBBLE_PAD_V = 8f
    const val GLASS_BLUR = 14f
    /** 聊天「+」加号面板：默认半透白玻璃底，主题包可用 panelColor 换成主题色调。 */
    const val PANEL = 0xD9FFFFFF.toInt()
    /** 加号面板单个图标磁贴底色（半透白玻璃）。 */
    const val PANEL_ITEM = 0x99FFFFFF.toInt()
    const val PANEL_RADIUS = 24f
    const val PANEL_ITEM_RADIUS = 16f
    const val PANEL_ICON_SIZE = 34f
    /** 面板描边线宽 dp：配合 panelBorderColor 使用（panelColor 全透明 0x00000000 时用线框界定面板区域）。 */
    const val PANEL_BORDER_WIDTH = 1f
    /** 内置壁纸在打包阶段已预烘焙虚化，运行时默认关闭 GPU RenderEffect 模糊以保障流畅度。 */
    const val WALLPAPER_BLUR = 0f
    const val ROW_MIN_HEIGHT = 24f
    const val ROW_MAX_HEIGHT = 160f
}
