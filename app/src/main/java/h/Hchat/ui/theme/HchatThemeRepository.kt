package h.Hchat.ui.theme

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import h.Hchat.BuildConfig
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import java.io.File

internal enum class HchatThemeSource(val label: String) {
    BUILTIN("内置"),
    IMPORTED("已导入")
}

internal data class HchatThemeEntry(
    val id: String,
    val name: String,
    val version: String,
    val appearance: HchatThemeAppearance,
    val description: String,
    val source: HchatThemeSource,
    val fileName: String
)

internal data class HchatThemeImportResult(
    val ok: Boolean,
    val message: String
)

/**
 * 主题包仓库：内置 assets/themes 下的 .hctheme.json + 用户导入（Hchat/themes 目录）。
 * 同一 id 冲突时用户导入优先；主题包校验失败统一回落到内置默认。
 */
internal object HchatThemeRepository {

    private const val TAG = "[Hchat:Theme]"
    private const val ASSET_DIR = "themes"
    private const val USER_DIR_NAME = "themes"
    private const val EXTENSION = ".hctheme.json"

    fun list(context: Context): List<HchatThemeEntry> {
        // 同 id 时：版本更高者胜；版本相同以内置为准（用户导入的旧副本不会盖掉模块自带的新版主题包）
        val byId = LinkedHashMap<String, HchatThemeEntry>()
        for (entry in builtinEntries(context)) {
            byId[entry.id] = entry
        }
        for (entry in importedEntries(context)) {
            val builtin = byId[entry.id]
            if (builtin == null) {
                byId[entry.id] = entry
            } else if (versionGreater(entry.version, builtin.version)) {
                byId[entry.id] = entry
            }
        }
        return byId.values.sortedWith(
            compareBy<HchatThemeEntry> { it.source.ordinal }
                .thenBy { it.name }
                .thenBy { it.id }
        )
    }

    private fun versionGreater(a: String, b: String): Boolean {
        val left = a.split('.')
        val right = b.split('.')
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val l = left.getOrNull(index)?.toIntOrNull() ?: 0
            val r = right.getOrNull(index)?.toIntOrNull() ?: 0
            if (l != r) return l > r
        }
        return false
    }

    fun find(context: Context, id: String): HchatThemeEntry? =
        list(context).firstOrNull { it.id == id }

    /**
     * 解析指定主题包；任何校验失败（找不到 / extends 缺失 / 成环 / 字段非法）都回落内置默认。
     */
    fun resolveTheme(context: Context, packId: String?, requested: HchatThemeAppearance): HchatTheme {
        val fallback = HchatThemeResolver.builtin(requested)
        if (packId.isNullOrBlank()) return fallback
        val entry = find(context, packId)
        if (entry == null) {
            HLog.e("$TAG 主题包不存在：$packId")
            return fallback
        }
        val chain = ArrayList<HchatThemePack>()
        val visited = HashSet<String>()
        var current: HchatThemeEntry? = entry
        while (current != null) {
            if (visited.size >= 4 || !visited.add(current.id)) {
                HLog.e("$TAG 主题包继承链非法：$packId")
                return fallback
            }
            val parsed = readEntry(context, current)
            val pack = parsed.pack
            if (pack == null) {
                HLog.e("$TAG 主题包校验失败，回落内置默认：${current.id} ${parsed.report.fatal.joinToString("；")}")
                return fallback
            }
            chain += pack
            val parentId = pack.extendsId
            if (parentId == null) {
                current = null
            } else {
                val parent = find(context, parentId)
                if (parent == null) {
                    HLog.e("$TAG 缺少父主题包：$parentId")
                    return fallback
                }
                current = parent
            }
        }
        if (chain.isEmpty()) return fallback
        return HchatThemeResolver.resolve(chain[0], chain.drop(1), requested)
    }

    fun importFromUri(context: Context, uri: Uri): HchatThemeImportResult {
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.reader(Charsets.UTF_8).readText()
            }
        } catch (_: Throwable) {
            null
        }
        if (text.isNullOrBlank()) return HchatThemeImportResult(false, "读取文件失败或内容为空")
        val parsed = HchatThemeParser.parse(text)
        val pack = parsed.pack
        if (pack == null) {
            val reason = parsed.report.fatal.firstOrNull() ?: "主题包校验失败"
            return HchatThemeImportResult(false, "导入失败：$reason")
        }
        val dir = userDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return HchatThemeImportResult(false, "无法创建主题目录")
        }
        val file = File(dir, sanitizeFileName(pack.id) + EXTENSION)
        try {
            file.writeText(text, Charsets.UTF_8)
        } catch (_: Throwable) {
            return HchatThemeImportResult(false, "保存主题包失败")
        }
        val warning = parsed.report.warnings.firstOrNull()
        val suffix = if (warning != null) "（$warning）" else ""
        return HchatThemeImportResult(true, "已导入「${pack.name}」$suffix")
    }

    fun deleteImported(context: Context, id: String): Boolean {
        val dir = userDir(context)
        val files = dir.listFiles() ?: return false
        var deleted = false
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(EXTENSION)) continue
            val parsed = parseFile(file)
            if (parsed.pack?.id == id) {
                if (file.delete()) deleted = true
            }
        }
        return deleted
    }

    /**
     * 内置主题包在模块 APK 的 assets 里；模块运行在微信进程时 hostContext.assets 是微信的资源，
     * 所以必须用模块自己的 Context（createPackageContext）才能读到 themes 目录。
     */
    private fun moduleAssets(context: Context): AssetManager? {
        val candidates = ArrayList<Context>(2)
        candidates += context
        val packageContext = try {
            context.createPackageContext(
                BuildConfig.APPLICATION_ID,
                Context.CONTEXT_IGNORE_SECURITY
            )
        } catch (_: Throwable) {
            null
        }
        if (packageContext != null) candidates += packageContext
        for (candidate in candidates) {
            val names = try {
                candidate.assets.list(ASSET_DIR)?.toList() ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
            if (names.isNotEmpty()) return candidate.assets
        }
        return null
    }

    private fun builtinEntries(context: Context): List<HchatThemeEntry> {
        val assets = moduleAssets(context) ?: return emptyList()
        val names: List<String> = try {
            assets.list(ASSET_DIR)?.toList() ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        val out = ArrayList<HchatThemeEntry>()
        for (name in names) {
            if (!name.endsWith(".json")) continue
            val parsed = parseAsset(context, name)
            val pack = parsed.pack
            if (pack == null) {
                HLog.e("$TAG 内置主题包校验失败：$name ${parsed.report.fatal.joinToString("；")}")
                continue
            }
            out += pack.toEntry(HchatThemeSource.BUILTIN, name)
        }
        return out
    }

    private fun importedEntries(context: Context): List<HchatThemeEntry> {
        val dir = userDir(context)
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles() ?: return emptyList()
        val out = ArrayList<HchatThemeEntry>()
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(EXTENSION)) continue
            val parsed = parseFile(file)
            val pack = parsed.pack
            if (pack == null) {
                HLog.e("$TAG 已导入主题包校验失败：${file.name} ${parsed.report.fatal.joinToString("；")}")
                continue
            }
            out += pack.toEntry(HchatThemeSource.IMPORTED, file.name)
        }
        return out
    }

    private fun readEntry(context: Context, entry: HchatThemeEntry): HchatThemeParseResult {
        return when (entry.source) {
            HchatThemeSource.BUILTIN -> parseAsset(context, entry.fileName)
            HchatThemeSource.IMPORTED -> parseFile(File(userDir(context), entry.fileName))
        }
    }

    private fun parseAsset(context: Context, assetName: String): HchatThemeParseResult {
        val assets = moduleAssets(context) ?: return HchatThemeParser.parse(null)
        val text = try {
            assets.open("$ASSET_DIR/$assetName").use { input ->
                input.reader(Charsets.UTF_8).readText()
            }
        } catch (_: Throwable) {
            null
        }
        return HchatThemeParser.parse(text)
    }

    private fun parseFile(file: File): HchatThemeParseResult {
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
        return HchatThemeParser.parse(text)
    }

    private fun userDir(context: Context): File = File(HchatStorage.storageDir(context), USER_DIR_NAME)

    private fun sanitizeFileName(raw: String): String {
        val builder = StringBuilder()
        for (ch in raw.lowercase()) {
            if (ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_') {
                builder.append(ch)
            } else {
                builder.append('_')
            }
        }
        val cleaned = builder.toString().take(64)
        return if (cleaned.isEmpty()) "theme" else cleaned
    }
}

private fun HchatThemePack.toEntry(source: HchatThemeSource, fileName: String): HchatThemeEntry =
    HchatThemeEntry(
        id = id,
        name = name,
        version = version,
        appearance = appearance,
        description = description,
        source = source,
        fileName = fileName
    )