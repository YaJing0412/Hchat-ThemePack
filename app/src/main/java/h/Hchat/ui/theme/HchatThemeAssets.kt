package h.Hchat.ui.theme

import android.content.Context
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 主题包资源（背景图 / 气泡图 / 底栏图标等）。
 *
 * - 主题包容器是 zip：根目录 `theme.json` + `assets/...`；
 * - 资源统一解压到 `Hchat/theme_assets/<packId>/`，zip 内 `assets/a/b.png` → `<packId>/a/b.png`；
 * - 所有路径做穿越校验，任何 `..` / 绝对路径 / 越界都拒绝。
 */
internal object HchatThemeAssets {

    private const val TAG = "[Hchat:Theme:Assets]"
    private const val DIRECTORY_NAME = "theme_assets"
    private const val ZIP_ASSET_PREFIX = "assets/"
    private const val MAX_ASSET_BYTES = 16L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 64L * 1024L * 1024L

    fun dirFor(context: Context, packId: String): File =
        File(File(HchatStorage.storageDir(context), DIRECTORY_NAME), sanitize(packId))

    fun resolve(context: Context, packId: String?, relative: String?): File? {
        if (packId.isNullOrBlank() || relative.isNullOrBlank()) return null
        val clean = relative.trim().replace('\\', '/')
        if (!isSafeRelative(clean)) return null
        val base = dirFor(context, packId)
        val file = File(base, clean)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    /** 解压 zip 流里 `assets/` 下的全部文件到主题资源目录。返回成功写入的文件数。 */
    fun extract(context: Context, packId: String, input: InputStream): Int {
        val base = dirFor(context, packId)
        var count = 0
        var total = 0L
        try {
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val rawName = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && rawName.startsWith(ZIP_ASSET_PREFIX)) {
                        val rel = rawName.removePrefix(ZIP_ASSET_PREFIX)
                        if (!isSafeRelative(rel)) {
                            HLog.e("$TAG 忽略非法资源路径：$rawName")
                            continue
                        }
                        val target = File(base, rel)
                        val parent = target.parentFile
                        if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                            HLog.e("$TAG 无法创建资源目录：${parent.absolutePath}")
                            continue
                        }
                        var written = 0L
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                written += read
                                total += read
                                if (written > MAX_ASSET_BYTES || total > MAX_TOTAL_BYTES) {
                                    error("主题包资源超过大小上限")
                                }
                                output.write(buffer, 0, read)
                            }
                            output.fd.sync()
                        }
                        count++
                    }
                    zip.closeEntry()
                }
            }
        } catch (t: Throwable) {
            HLog.e("$TAG 解压主题资源失败：$packId ${t.message}", t)
            return 0
        }
        return count
    }

    fun delete(context: Context, packId: String) {
        val dir = dirFor(context, packId)
        if (dir.isDirectory) dir.deleteRecursively()
    }

    fun isSafeRelative(path: String): Boolean {
        val clean = path.trim()
        if (clean.isEmpty() || clean.startsWith("/") || clean.contains("..") || clean.contains("://")) {
            return false
        }
        val parts = clean.split('/')
        return parts.all { it.isNotEmpty() && it != "." && !it.startsWith(".") }
    }

    private fun sanitize(raw: String): String {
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
