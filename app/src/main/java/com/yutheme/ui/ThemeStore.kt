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
 * 配置（启用开关 + 当前主题 id）存模块自己的 SharedPreferences；
 * 导入的主题包存 `filesDir/themes/<id>.hctheme.zip`，微信进程里通过广播向这里取。
 */
object ThemeStore {
    private const val PREFS = "yutheme_config"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_THEME_ID = "themeId"
    const val BUILTIN_ID = BridgeProtocol.BUILTIN_THEME_ID
    private const val MAX_ZIP_BYTES = 600 * 1024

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

    private fun themesDir(ctx: Context): File = File(ctx.filesDir, "themes").apply { mkdirs() }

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

    fun list(ctx: Context): List<ThemeInfo> {
        val out = ArrayList<ThemeInfo>()
        builtinPack()?.let { out.add(infoOf(it, true)) }
        val dir = themesDir(ctx)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".hctheme.zip") } ?: emptyArray()
        for (f in files.sortedBy { it.name }) {
            val pack = try {
                ThemePack.parse(f.readBytes())
            } catch (_: Throwable) {
                null
            } ?: continue
            out.add(infoOf(pack, false))
        }
        return out
    }

    fun readThemeBytes(ctx: Context, id: String?): ByteArray? {
        if (id.isNullOrBlank()) return null
        if (id == BUILTIN_ID) return VisionGlassBuiltin.zipBytes()
        val f = File(themesDir(ctx), "${sanitize(id)}.hctheme.zip")
        if (!f.isFile) return null
        return try {
            if (f.length() > MAX_ZIP_BYTES) null else f.readBytes()
        } catch (_: Throwable) {
            null
        }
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
        val f = File(themesDir(ctx), "${sanitize(id)}.hctheme.zip")
        val ok = f.isFile && f.delete()
        if (selectedId(ctx) == id) select(ctx, BUILTIN_ID)
        return ok
    }

    /** 通知微信进程（已注册动态广播接收器）配置变了，立刻热切换。 */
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
