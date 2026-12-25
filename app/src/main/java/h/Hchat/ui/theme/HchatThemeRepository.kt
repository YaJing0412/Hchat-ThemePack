package h.Hchat.ui.theme

import android.content.Context
import android.net.Uri
import h.Hchat.BuildConfig
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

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
 * 主题包仓库。
 *
 * 容器两种形态：
 * - `.hctheme.zip`（推荐）：根 `theme.json` + `assets/...` 资源文件；
 * - `.hctheme.json`（旧版）：纯 JSON，无资源。
 *
 * 内置包在模块 APK 的 `assets/themes/`；用户导入在 `Hchat/themes/`；资源解压到 `Hchat/theme_assets/<id>/`。
 * 同一 id 冲突时版本高者胜；校验失败统一回落到内置默认。
 */
internal object HchatThemeRepository {

    private const val TAG = "[Hchat:Theme]"
    private const val ASSET_DIR = "themes"
    private const val USER_DIR_NAME = "themes"
    private const val EXTENSION_JSON = ".hctheme.json"
    private const val EXTENSION_ZIP = ".hctheme.zip"
    private const val ZIP_ENTRY_THEME = "theme.json"
    private const val MAX_ZIP_BYTES = 24 * 1024 * 1024

    fun list(context: Context): List<HchatThemeEntry> {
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
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    total += read
                    if (total > MAX_ZIP_BYTES) return HchatThemeImportResult(false, "主题包不能超过 24 MB")
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }
        } catch (_: Throwable) {
            null
        }
        if (bytes == null || bytes.isEmpty()) return HchatThemeImportResult(false, "读取文件失败或内容为空")
        val isZip = looksLikeZip(bytes)
        val parsed = if (isZip) parseZipBytes(bytes) else HchatThemeParser.parse(String(bytes, Charsets.UTF_8))
        val pack = parsed.pack
        if (pack == null) {
            val reason = parsed.report.fatal.firstOrNull() ?: "主题包校验失败"
            return HchatThemeImportResult(false, "导入失败：$reason")
        }
        val dir = userDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return HchatThemeImportResult(false, "无法创建主题目录")
        }
        val base = sanitizeFileName(pack.id)
        val file = File(dir, base + if (isZip) EXTENSION_ZIP else EXTENSION_JSON)
        try {
            file.writeBytes(bytes)
        } catch (_: Throwable) {
            return HchatThemeImportResult(false, "保存主题包失败")
        }
        // 同一 id 的另一种格式旧文件清掉，避免列表重复
        val sibling = File(dir, base + if (isZip) EXTENSION_JSON else EXTENSION_ZIP)
        if (sibling.exists()) sibling.delete()
        if (isZip) {
            HchatThemeAssets.extract(context, pack.id, ByteArrayInputStream(bytes))
        } else {
            HchatThemeAssets.delete(context, pack.id)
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
            if (!file.isFile || !isThemeFile(file.name)) continue
            val parsed = parseFile(file)
            if (parsed.pack?.id == id) {
                if (file.delete()) deleted = true
            }
        }
        if (deleted) HchatThemeAssets.delete(context, id)
        return deleted
    }

    private fun isThemeFile(name: String): Boolean =
        name.endsWith(EXTENSION_JSON) || name.endsWith(EXTENSION_ZIP)

    private fun looksLikeZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] in 0x03..0x05 && bytes[3] in 0x04..0x06

    private fun parseZipBytes(bytes: ByteArray): HchatThemeParseResult =
        parseZipStream(ByteArrayInputStream(bytes))

    private fun parseZipStream(input: InputStream): HchatThemeParseResult {
        var themeText: String? = null
        var rootText: String? = null
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && (name == ZIP_ENTRY_THEME || name.endsWith("/$ZIP_ENTRY_THEME"))) {
                        if (themeText == null || name == ZIP_ENTRY_THEME) {
                            val text = readLimitedText(zip.readBytes())
                            if (name == ZIP_ENTRY_THEME) rootText = text else themeText = text
                        }
                    }
                    zip.closeEntry()
                }
            }
        } catch (_: Throwable) {
            return HchatThemeParser.parse(null)
        }
        return HchatThemeParser.parse(rootText ?: themeText)
    }

    private fun readLimitedText(bytes: ByteArray): String {
        val max = 262_144
        return if (bytes.size > max) {
            String(bytes, 0, max, Charsets.UTF_8)
        } else {
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun moduleContext(context: Context): Context? {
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
            if (names.isNotEmpty()) return candidate
        }
        return null
    }

    private fun builtinEntries(context: Context): List<HchatThemeEntry> {
        val module = moduleContext(context) ?: return emptyList()
        val names: List<String> = try {
            module.assets.list(ASSET_DIR)?.toList() ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        val out = ArrayList<HchatThemeEntry>()
        for (name in names) {
            if (!name.endsWith(EXTENSION_ZIP) && !name.endsWith(".json")) continue
            val parsed: HchatThemeParseResult
            var zipBytes: ByteArray? = null
            if (name.endsWith(EXTENSION_ZIP)) {
                zipBytes = try {
                    module.assets.open("$ASSET_DIR/$name").use { it.readBytes() }
                } catch (_: Throwable) {
                    null
                }
                parsed = if (zipBytes == null) {
                    HchatThemeParseResult(null, HchatThemeReport(false, listOf("读取失败"), emptyList()))
                } else {
                    parseZipBytes(zipBytes)
                }
            } else {
                val text = try {
                    module.assets.open("$ASSET_DIR/$name").use { it.reader(Charsets.UTF_8).readText() }
                } catch (_: Throwable) {
                    null
                }
                parsed = HchatThemeParser.parse(text)
            }
            val pack = parsed.pack
            if (pack == null) {
                HLog.e("$TAG 内置主题包校验失败：$name ${parsed.report.fatal.joinToString("；")}")
                continue
            }
            if (zipBytes != null) {
                HchatThemeAssets.extract(context, pack.id, ByteArrayInputStream(zipBytes))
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
            if (!file.isFile || !isThemeFile(file.name)) continue
            val parsed = parseFile(file)
            val pack = parsed.pack
            if (pack == null) {
                HLog.e("$TAG 已导入主题包校验失败：${file.name} ${parsed.report.fatal.joinToString("；")}")
                continue
            }
            if (file.name.endsWith(EXTENSION_ZIP)) {
                try {
                    file.inputStream().use { HchatThemeAssets.extract(context, pack.id, it) }
                } catch (_: Throwable) {
                }
            }
            out += pack.toEntry(HchatThemeSource.IMPORTED, file.name)
        }
        return out
    }

    private fun readEntry(context: Context, entry: HchatThemeEntry): HchatThemeParseResult {
        return when (entry.source) {
            HchatThemeSource.BUILTIN -> {
                val module = moduleContext(context) ?: return HchatThemeParser.parse(null)
                if (entry.fileName.endsWith(EXTENSION_ZIP)) {
                    val bytes = try {
                        module.assets.open("$ASSET_DIR/${entry.fileName}").use { it.readBytes() }
                    } catch (_: Throwable) {
                        null
                    } ?: return HchatThemeParser.parse(null)
                    parseZipBytes(bytes)
                } else {
                    val text = try {
                        module.assets.open("$ASSET_DIR/${entry.fileName}").use { it.reader(Charsets.UTF_8).readText() }
                    } catch (_: Throwable) {
                        null
                    }
                    HchatThemeParser.parse(text)
                }
            }
            HchatThemeSource.IMPORTED -> parseFile(File(userDir(context), entry.fileName))
        }
    }

    private fun parseFile(file: File): HchatThemeParseResult {
        return try {
            if (file.name.endsWith(EXTENSION_ZIP)) {
                file.inputStream().use { parseZipStream(it) }
            } else {
                HchatThemeParser.parse(file.readText(Charsets.UTF_8))
            }
        } catch (_: Throwable) {
            HchatThemeParser.parse(null)
        }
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
