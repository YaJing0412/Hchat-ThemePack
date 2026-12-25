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
import org.json.JSONObject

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
    val message: String,
    val id: String? = null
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

    /** 读取主题包原始字节：内置走 [readBuiltin]，已导入读用户目录文件。用于导出/克隆编辑。 */
    fun readRawBytes(context: Context, entry: HchatThemeEntry): ByteArray? = when (entry.source) {
        HchatThemeSource.BUILTIN -> readBuiltin(context, entry.fileName)
        HchatThemeSource.IMPORTED -> try {
            val file = File(userDir(context), entry.fileName)
            if (file.isFile) file.readBytes() else null
        } catch (_: Throwable) {
            null
        }
    }

    /** 导出建议文件名：`<id>-v<version>.hctheme.(zip|json)`。 */
    fun exportFileName(entry: HchatThemeEntry): String {
        val ext = if (entry.fileName.endsWith(EXTENSION_ZIP)) EXTENSION_ZIP else EXTENSION_JSON
        return "${sanitizeFileName(entry.id)}-v${sanitizeFileName(entry.version)}$ext"
    }

    /**
     * 新建自定义主题：克隆基础主题包（默认内置 VisionGlass），覆盖 tokens/legacy 里可编辑的颜色，
     * 重新打包写入用户主题目录并解压资源，返回新包 id（调用方用 [HchatThemeStore.select] 应用）。
     *
     * [colorOverrides] 值形如 `#RRGGBB` / `#AARRGGBB`；只接受主题注册表里的颜色类 token。
     */
    fun createCustomTheme(
        context: Context,
        base: HchatThemeEntry?,
        name: String,
        colorOverrides: Map<String, String>
    ): HchatThemeImportResult {
        val baseEntry = base ?: builtinEntries(context).firstOrNull()
            ?: return HchatThemeImportResult(false, "找不到可用于克隆的基础主题")
        val raw = readRawBytes(context, baseEntry)
            ?: return HchatThemeImportResult(false, "读取基础主题失败")
        val themeText = readThemeJson(raw)
            ?: return HchatThemeImportResult(false, "基础主题缺少 theme.json")
        val root = try {
            JSONObject(themeText)
        } catch (_: Throwable) {
            return HchatThemeImportResult(false, "基础主题不是合法 JSON")
        }
        val cleaned = LinkedHashMap<String, String>()
        for ((key, value) in colorOverrides) {
            val normalized = normalizeHexColor(value) ?: continue
            if (HchatTokenRegistry.spec(key)?.kind == HchatTokenKind.COLOR) cleaned[key] = normalized
        }
        val cleanName = name.trim().ifEmpty { "我的主题" }.take(24)
        val newId = "custom.t" + java.lang.Long.toString(System.currentTimeMillis() and 0xFFFFFFFL, 36)
        try {
            root.put("id", newId)
            root.put("name", cleanName)
            root.put("version", "1.0.0")
            root.put("author", "我")
            root.put("description", "基于「${baseEntry.name}」自定义")
            root.remove("extends")
            val tokens = root.optJSONObject("tokens") ?: JSONObject().also { root.put("tokens", it) }
            for ((key, value) in cleaned) tokens.put(key, value)
            // 组件级值优先于 tokens，气泡文字色要同步改，否则主题值不生效
            val bubbleComp = root.optJSONObject("components")?.optJSONObject("widget.messageBubble")
            if (bubbleComp != null) {
                cleaned["bubbleInText"]?.let { bubbleComp.put("bubbleInText", it) }
                cleaned["bubbleOutText"]?.let { bubbleComp.put("bubbleOutText", it) }
            }
            val legacy = root.optJSONObject("legacy") ?: JSONObject().also { root.put("legacy", it) }
            val textCfg = legacy.optJSONObject("Hchat_message_text_color_config")
                ?: JSONObject().also { legacy.put("Hchat_message_text_color_config", it) }
            cleaned["bubbleInText"]?.let { textCfg.put("message_text_color_left_light", it) }
            cleaned["bubbleOutText"]?.let { textCfg.put("message_text_color_right_light", it) }
            textCfg.put("message_text_color_enable", true)
        } catch (_: Throwable) {
            return HchatThemeImportResult(false, "生成主题内容失败")
        }
        val rebuilt = try {
            rebuildZip(raw, root.toString())
        } catch (_: Throwable) {
            null
        } ?: return HchatThemeImportResult(false, "重新打包主题失败")
        val parsed = parseZipBytes(rebuilt)
        if (parsed.pack == null) {
            val reason = parsed.report.fatal.firstOrNull() ?: "校验失败"
            return HchatThemeImportResult(false, "生成的主题包未通过校验：$reason")
        }
        val dir = userDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return HchatThemeImportResult(false, "无法创建主题目录")
        }
        val file = File(dir, sanitizeFileName(newId) + EXTENSION_ZIP)
        try {
            file.writeBytes(rebuilt)
        } catch (_: Throwable) {
            return HchatThemeImportResult(false, "保存主题包失败")
        }
        HchatThemeAssets.extract(context, newId, ByteArrayInputStream(rebuilt))
        return HchatThemeImportResult(true, "已保存自定义主题「$cleanName」", newId)
    }

    private fun normalizeHexColor(raw: String): String? {
        val text = raw.trim().removePrefix("#").uppercase()
        return when {
            text.length == 6 && text.all { it in "0123456789ABCDEF" } -> "#FF$text"
            text.length == 8 && text.all { it in "0123456789ABCDEF" } -> "#$text"
            else -> null
        }
    }

    private fun readThemeJson(zipBytes: ByteArray): String? {
        return try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val entryName = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && (entryName == ZIP_ENTRY_THEME || entryName.endsWith("/$ZIP_ENTRY_THEME"))) {
                        val text = readLimitedText(zip.readBytes())
                        zip.closeEntry()
                        return text
                    }
                    zip.closeEntry()
                }
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun rebuildZip(raw: ByteArray, newThemeJson: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(raw.size + 256)
        java.util.zip.ZipOutputStream(out).use { zos ->
            ZipInputStream(ByteArrayInputStream(raw)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val entryName = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && entryName == ZIP_ENTRY_THEME) {
                        zos.putNextEntry(java.util.zip.ZipEntry(ZIP_ENTRY_THEME))
                        zos.write(newThemeJson.toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    } else if (entry.isDirectory) {
                        zos.putNextEntry(java.util.zip.ZipEntry(if (entryName.endsWith("/")) entryName else "$entryName/"))
                        zos.closeEntry()
                    } else {
                        zos.putNextEntry(java.util.zip.ZipEntry(entryName))
                        zis.copyTo(zos)
                        zos.closeEntry()
                    }
                    zis.closeEntry()
                }
            }
        }
        return out.toByteArray()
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

    /** 模块 APK 内置主题包清单。固定列表而不是 assets.list()：host 进程里 context.assets 是微信资源，动态扫会读到空。 */
    private val BUILTIN_THEME_FILES = listOf("visionglass.hctheme.zip")

    /**
     * 按文件名读内置 assets。依次回退：
     * 1) host context（正常是微信资源，读不到）；
     * 2) 模块包 Context 的 assets（微信若对模块做了隐藏应用，createPackageContext 会失败）；
     * 3) 直接按 zip 打开模块 APK 读 `assets/themes/<name>`（绕过 PackageManager）；
     * 4) 编译进 dex 的 base64 兜底副本（路径全断时仍可用）。
     */
    private fun readBuiltin(context: Context, name: String): ByteArray? {
        val entryPath = "assets/$ASSET_DIR/$name"
        try {
            context.assets.open("$ASSET_DIR/$name").use { return it.readBytes() }
        } catch (_: Throwable) {
        }
        try {
            val moduleCtx = context.createPackageContext(
                BuildConfig.APPLICATION_ID,
                Context.CONTEXT_IGNORE_SECURITY
            )
            moduleCtx.assets.open("$ASSET_DIR/$name").use { return it.readBytes() }
        } catch (_: Throwable) {
        }
        for (apk in moduleApkCandidates(context)) {
            try {
                java.util.zip.ZipFile(apk).use { zip ->
                    val entry = zip.getEntry(entryPath)
                    if (entry != null) {
                        zip.getInputStream(entry).use { return it.readBytes() }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        // 最后兜底：模块 APK 被隐藏应用策略屏蔽时，任何文件路径都拿不到，
        // 用编译进 dex 的 base64 副本（与 assets/themes 下同名 zip 同字节）。
        if (name == VisionGlassBuiltin.FILE_NAME) {
            try {
                val bytes = VisionGlassBuiltin.zipBytes()
                if (bytes.isNotEmpty()) return bytes
            } catch (_: Throwable) {
            }
        }
        return null
    }

    /** 通过 classloader 的 pathList.dexElements[].path 找模块 APK 路径（隐藏应用下 PackageManager 不可用）。 */
    private fun moduleApksFromClassLoader(): List<String> {
        val out = ArrayList<String>(2)
        try {
            var cl: ClassLoader? = HchatThemeRepository::class.java.classLoader
            var guard = 0
            while (cl != null && guard < 8) {
                guard++
                val pathListField = fieldInHierarchy(cl.javaClass, "pathList")
                if (pathListField != null) {
                    try {
                        pathListField.isAccessible = true
                        val pathList = pathListField.get(cl)
                        val dexElementsField = pathList?.let { fieldInHierarchy(it.javaClass, "dexElements") }
                        if (pathList != null && dexElementsField != null) {
                            dexElementsField.isAccessible = true
                            val elements = dexElementsField.get(pathList) as? Array<*>
                            if (elements != null) {
                                for (e in elements) {
                                    val el = e ?: continue
                                    val pathField = fieldInHierarchy(el.javaClass, "path")
                                    if (pathField == null) continue
                                    pathField.isAccessible = true
                                    val file = pathField.get(el)
                                    if (file is File && file.isFile && file.name.endsWith(".apk")) {
                                        val abs = file.absolutePath
                                        if (!out.contains(abs)) out += abs
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
                cl = cl.parent
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun fieldInHierarchy(type: Class<*>, name: String): java.lang.reflect.Field? {
        var k: Class<*>? = type
        while (k != null) {
            try {
                return k.getDeclaredField(name)
            } catch (_: Throwable) {
            }
            k = k.superclass
        }
        return null
    }

    /** 模块 APK 文件路径：先问 PackageManager，失败则扫 /data/app。 */
    private fun moduleApkCandidates(context: Context): List<String> {
        val out = ArrayList<String>(5)
        for (apk in moduleApksFromClassLoader()) {
            if (File(apk).isFile && !out.contains(apk)) out += apk
        }
        // /proc/self/maps 里映射到的 h.Hchat 模块文件 → 推导 base.apk
        try {
            File("/proc/self/maps").forEachLine { line ->
                if (!line.contains("/h.Hchat-")) return@forEachLine
                val p = line.trim().substringAfterLast(' ')
                val at = p.indexOf("/h.Hchat-")
                if (at < 0) return@forEachLine
                val next = p.indexOf('/', at + 1)
                if (next < 0) return@forEachLine
                val apk = p.substring(0, next) + "/base.apk"
                if (File(apk).isFile && !out.contains(apk)) out += apk
            }
        } catch (_: Throwable) {
        }
        try {
            val info = context.packageManager.getPackageInfo(BuildConfig.APPLICATION_ID, 0)
            val src = info.applicationInfo?.sourceDir
            if (!src.isNullOrEmpty() && File(src).isFile) out += src
        } catch (_: Throwable) {
        }
        try {
            val level1 = File("/data/app").listFiles()
            if (level1 != null) {
                for (d in level1) {
                    if (!d.isDirectory) continue
                    val direct = File(d, "base.apk")
                    if (d.name.startsWith(BuildConfig.APPLICATION_ID + "-") && direct.isFile) {
                        if (!out.contains(direct.absolutePath)) out += direct.absolutePath
                        continue
                    }
                    val subs = d.listFiles() ?: continue
                    for (sub in subs) {
                        if (sub.isDirectory && sub.name.startsWith(BuildConfig.APPLICATION_ID + "-")) {
                            val apk = File(sub, "base.apk")
                            if (apk.isFile && !out.contains(apk.absolutePath)) out += apk.absolutePath
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun builtinEntries(context: Context): List<HchatThemeEntry> {
        val out = ArrayList<HchatThemeEntry>()
        for (name in BUILTIN_THEME_FILES) {
            val bytes = readBuiltin(context, name)
            if (bytes == null) {
                HLog.e("$TAG 内置主题包读取失败：$name，APK 候选=${moduleApkCandidates(context).joinToString("|")}")
                continue
            }
            val isZip = name.endsWith(EXTENSION_ZIP)
            val parsed = if (isZip) {
                parseZipBytes(bytes)
            } else {
                HchatThemeParser.parse(String(bytes, Charsets.UTF_8))
            }
            val pack = parsed.pack
            if (pack == null) {
                HLog.e("$TAG 内置主题包校验失败：$name ${parsed.report.fatal.joinToString("；")}")
                continue
            }
            if (isZip) {
                HchatThemeAssets.extract(context, pack.id, ByteArrayInputStream(bytes))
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
                val bytes = readBuiltin(context, entry.fileName) ?: return HchatThemeParser.parse(null)
                if (entry.fileName.endsWith(EXTENSION_ZIP)) {
                    parseZipBytes(bytes)
                } else {
                    HchatThemeParser.parse(String(bytes, Charsets.UTF_8))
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
