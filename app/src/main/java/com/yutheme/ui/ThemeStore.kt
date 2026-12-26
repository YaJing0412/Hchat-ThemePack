package com.yutheme.ui

import android.content.Context
import android.net.Uri
import com.yutheme.bridge.BridgeProtocol
import com.yutheme.theme.Theme
import com.yutheme.theme.ThemeDefaults
import com.yutheme.theme.ThemePack
import com.yutheme.theme.VisionGlassBuiltin
import java.io.File

/**
 * 模块 App 进程侧的主题仓库 / 配置存储。
 *  - 配置（启用开关 + 当前主题 id）存模块自己的 SharedPreferences；
 *  - 内置主题来自 APK assets/themes 目录下的 .hctheme.zip（VisionGlass 另有 [VisionGlassBuiltin] 字节兜底）；
 *  - 已导入主题存 `filesDir/themes/<id>.hctheme.zip`；
 *  - 免导入热加载目录：`/sdcard/Android/data/com.yutheme/files/themes/`（adb push zip 即出现在列表，同 id 取较新）。
 * 微信进程里通过广播向这里取配置与主题包字节。
 */
object ThemeStore {
    private const val PREFS = "yutheme_config"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_THEME_ID = "themeId"
    const val BUILTIN_ID = BridgeProtocol.BUILTIN_THEME_ID
    private const val MAX_ZIP_BYTES = 600 * 1024
    private const val ASSET_DIR = "themes"
    private const val ZIP_SUFFIX = ".hctheme.zip"

    data class ThemeInfo(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val author: String,
        val builtin: Boolean,
        val accent: Int,
        val bubbleOut: Int,
        val background: Int
    )

    data class ImportResult(val ok: Boolean, val message: String, val id: String? = null)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
        notifyWeChat(ctx)
    }

    fun selectedId(ctx: Context): String = prefs(ctx).getString(KEY_THEME_ID, BUILTIN_ID) ?: BUILTIN_ID

    fun select(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_THEME_ID, id).apply()
        notifyWeChat(ctx)
    }

    /** 主动把当前配置再推一次（用于外部热加载目录更新后触发微信进程强制重读主题包）。 */
    fun refresh(ctx: Context) {
        notifyWeChat(ctx)
    }

    private fun themesDir(ctx: Context): File = File(ctx.filesDir, "themes").apply { mkdirs() }

    /** 免导入热加载目录：`/sdcard/Android/data/com.yutheme/files/themes/`（adb push zip 即可）。 */
    fun externalThemesDir(ctx: Context): File? = ctx.getExternalFilesDir("themes")

    private fun builtinPack(): ThemePack? = ThemePack.parse(VisionGlassBuiltin.zipBytes())

    private fun infoOf(pack: ThemePack, builtin: Boolean): ThemeInfo {
        val theme = pack.toTheme()
        return ThemeInfo(
            id = pack.id,
            name = pack.name,
            version = pack.version,
            description = pack.description,
            author = pack.author,
            builtin = builtin,
            accent = theme.color("accent", ThemeDefaults.ACCENT),
            bubbleOut = theme.color("bubbleOut", ThemeDefaults.BUBBLE_OUT),
            background = theme.color("backdropFallback", ThemeDefaults.BACKDROP_FALLBACK)
        )
    }

    /** 读取模块 APK assets/themes 下的全部内置主题（按文件名缓存解析结果）。 */
    private val assetPackCache = LinkedHashMap<String, ThemePack?>()

    private fun assetThemeEntries(ctx: Context): List<Pair<String, ThemePack>> {
        val out = ArrayList<Pair<String, ThemePack>>()
        val names = runCatching { ctx.assets.list(ASSET_DIR)?.toList() ?: emptyList() }.getOrDefault(emptyList())
        for (n in names.sorted()) {
            if (!n.endsWith(ZIP_SUFFIX, ignoreCase = true) && !n.endsWith(".json", ignoreCase = true)) continue
            val pack = assetPackCache.getOrPut(n) {
                runCatching { ctx.assets.open("$ASSET_DIR/$n").use { ThemePack.parse(it.readBytes()) } }.getOrNull()
            }
            if (pack != null) out.add(n to pack)
        }
        return out
    }

    /** 扫描内部目录 + 外部免导入目录中的所有 zip 文件。 */
    private fun scanZipFiles(ctx: Context): List<File> {
        val out = ArrayList<File>()
        val dirs = listOfNotNull(themesDir(ctx), externalThemesDir(ctx))
        for (d in dirs) {
            val files = d.listFiles { f -> f.isFile && f.name.endsWith(ZIP_SUFFIX, ignoreCase = true) } ?: continue
            for (f in files) {
                if (f.length() in 1..MAX_ZIP_BYTES) out.add(f)
            }
        }
        return out
    }

    fun list(ctx: Context): List<ThemeInfo> {
        val out = ArrayList<ThemeInfo>()
        // 1. 内置（assets/themes，含 VisionGlass + Aurora 等）
        val builtin = assetThemeEntries(ctx)
        if (builtin.isNotEmpty()) {
            for ((_, pack) in builtin) out.add(infoOf(pack, true))
        } else {
            builtinPack()?.let { out.add(infoOf(it, true)) }
        }
        // 2. 内部/外部 zip：同 id 取 mtime 较新的一个
        val chosen = HashMap<String, Pair<File, ThemePack>>()
        for (f in scanZipFiles(ctx)) {
            val pack = runCatching { ThemePack.parse(f.readBytes()) }.getOrNull() ?: continue
            if (pack.id == BUILTIN_ID) continue
            val prev = chosen[pack.id]
            if (prev == null || f.lastModified() > prev.first.lastModified()) chosen[pack.id] = f to pack
        }
        for (info in chosen.values.map { infoOf(it.second, false) }.sortedBy { it.name.lowercase() }) {
            out.add(info)
        }
        return out
    }

    fun readThemeBytes(ctx: Context, id: String?): ByteArray? {
        if (id.isNullOrBlank()) return null
        if (id == BUILTIN_ID) return VisionGlassBuiltin.zipBytes()

        // 1. 其他内置主题（assets/themes）
        for ((name, pack) in assetThemeEntries(ctx)) {
            if (pack.id == id) {
                val bytes = runCatching { ctx.assets.open("$ASSET_DIR/$name").use { it.readBytes() } }.getOrNull()
                if (bytes != null) return bytes
            }
        }
        // 2. 内部/外部目录：按解析出的 id 匹配，同 id 取较新
        var best: File? = null
        for (f in scanZipFiles(ctx)) {
            val pack = runCatching { ThemePack.parse(f.readBytes()) }.getOrNull() ?: continue
            if (pack.id != id) continue
            if (best == null || f.lastModified() > best.lastModified()) best = f
        }
        if (best != null) {
            return try {
                if (best.length() > MAX_ZIP_BYTES) null else best.readBytes()
            } catch (_: Throwable) {
                null
            }
        }
        return null
    }

    fun importFromUri(ctx: Context, uri: Uri): ImportResult {
        val bytes = try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_ZIP_BYTES) return ImportResult(false, "主题包超过 600KB 上限（微信进程广播桥限制）")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        }
        if (bytes == null || bytes.isEmpty()) return ImportResult(false, "读取文件失败")
        val pack = ThemePack.parse(bytes) ?: return ImportResult(false, "不是有效的 .hctheme.zip（需要根目录 theme.json，format=HchatTheme）")
        if (pack.id == BUILTIN_ID) return ImportResult(false, "主题 id 不能使用内置保留 id：$BUILTIN_ID")
        if (!pack.id.matches(Regex("^[a-z0-9]+([._-][a-z0-9]+)*$"))) return ImportResult(false, "主题 id 非法：${pack.id}")
        return try {
            val target = File(themesDir(ctx), "${pack.id}.hctheme.zip")
            target.writeBytes(bytes)
            ImportResult(true, "已导入：${pack.name}（${pack.id} v${pack.version}）", pack.id)
        } catch (t: Throwable) {
            ImportResult(false, "保存失败：${t.message}")
        }
    }

    fun delete(ctx: Context, id: String): Boolean {
        if (id == BUILTIN_ID) return false
        var ok = false
        val dirs = listOfNotNull(themesDir(ctx), externalThemesDir(ctx))
        for (d in dirs) {
            val files = d.listFiles { f -> f.isFile && f.name.endsWith(ZIP_SUFFIX, ignoreCase = true) } ?: continue
            for (f in files) {
                val pack = runCatching { ThemePack.parse(f.readBytes()) }.getOrNull()
                val match = (pack != null && pack.id == id) || f.name == "${sanitize(id)}$ZIP_SUFFIX"
                if (match && f.delete()) ok = true
            }
        }
        if (selectedId(ctx) == id) select(ctx, BUILTIN_ID)
        return ok
    }

    /** 通知微信进程（已注册动态广播接收器）配置变了，立刻热切换 / 重读主题包。 */
    private fun notifyWeChat(ctx: Context) {
        try {
            val intent = android.content.Intent(BridgeProtocol.ACTION_CONFIG_CHANGED).apply {
                setPackage("com.tencent.mm")
                addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra(BridgeProtocol.EXTRA_ENABLED, isEnabled(ctx))
                putExtra(BridgeProtocol.EXTRA_THEME_ID, selectedId(ctx))
            }
            ctx.sendBroadcast(intent)
        } catch (_: Throwable) {
        }
    }

    private fun sanitize(id: String): String = id.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64)

    fun themeOf(ctx: Context, id: String): Theme? = readThemeBytes(ctx, id)?.let { ThemePack.parse(it)?.toTheme() }
}
