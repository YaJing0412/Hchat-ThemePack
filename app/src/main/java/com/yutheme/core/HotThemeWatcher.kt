package com.yutheme.core

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.yutheme.theme.Theme
import com.yutheme.theme.ThemePack
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 主题包免装 APK 热加载监听器。
 *
 * 监听微信自己的应用外置目录（adb / 文件管理器可直接 push，无需存储权限）：
 *   /sdcard/Android/data/com.tencent.mm/files/YuTheme/
 * 以及兼容路径 /sdcard/YuTheme/（若可读）。
 *
 * 支持 3 种投放方式（按优先级）：
 *  1. 散装目录：YuTheme/theme.json + YuTheme/assets/ 下全部资源 —— 改完 JSON 直接 push，最常用
 *  2. active.txt：内容写 zip 文件名或子目录名，指定加载某一个包
 *  3. 多个候选：YuTheme 目录下的 .hctheme.zip 或 <pack>/theme.json+assets/，取最新修改的一个
 *
 * 仅在微信处于前台时每 1.2s 做一次轻量文件 stat 签名比对；签名变化才解析，解析在独立线程执行，
 * 结果回主线程交给 [ThemeEngine] 应用（优先级高于模块 App 里选中的主题；删除热加载文件自动回退）。
 */
object HotThemeWatcher {
    private const val TAG = "YuTheme"
    private const val POLL_MS = 1200L
    private const val DIR_NAME = "YuTheme"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "YuThemeHot").apply { isDaemon = true }
    }
    private val scheduled = AtomicBoolean(false)

    @Volatile
    private var running = false

    @Volatile
    private var foreground = false

    @Volatile
    private var applied = false

    private var dirs: List<File> = emptyList()
    private var lastSig: String = "<none>"
    private var listener: ((Theme?, String?) -> Unit)? = null

    fun start(app: Application, onHotTheme: (Theme?, String?) -> Unit) {
        if (running) return
        running = true
        listener = onHotTheme
        val list = ArrayList<File>()
        runCatching {
            app.getExternalFilesDir(null)?.let { list.add(File(it, DIR_NAME)) }
        }
        runCatching { list.add(File("/sdcard/Android/data/${app.packageName}/files/$DIR_NAME")) }
        runCatching { list.add(File("/sdcard/$DIR_NAME")) }
        dirs = list.distinctBy { it.absolutePath }
        Log.i(TAG, "HOT watcher started dirs=${dirs.joinToString { it.absolutePath }}")
        schedule(350L)
    }

    fun setForeground(fg: Boolean) {
        val changed = foreground != fg
        foreground = fg
        if (fg && changed && running) schedule(0L)
    }

    private fun schedule(delayMs: Long) {
        if (!running) return
        if (!scheduled.compareAndSet(false, true)) return
        mainHandler.postDelayed(pollRunnable, delayMs)
    }

    private val pollRunnable = Runnable {
        scheduled.set(false)
        if (!running) return@Runnable
        val fg = foreground
        val snapshot = dirs
        worker.execute {
            try {
                if (fg) {
                    val sig = computeSignature(snapshot)
                    if (sig != lastSig) {
                        val res = loadHotPack(snapshot)
                        lastSig = sig
                        if (res.invalid != null) {
                            Log.w(TAG, "HOT pack ignored: ${res.invalid}")
                        } else if (res.theme != null) {
                            Log.i(TAG, "HOT pack loaded: id=${res.theme.id} name=${res.theme.name} v=${res.theme.version} from=${res.desc}")
                            mainHandler.post {
                                applied = true
                                listener?.invoke(res.theme, res.desc)
                            }
                        } else {
                            // 热加载文件被清空/删除：回退到模块 App 里选中的主题
                            mainHandler.post {
                                if (applied) {
                                    applied = false
                                    Log.i(TAG, "HOT pack removed -> revert to configured theme")
                                    listener?.invoke(null, null)
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "HOT poll error: ${t.message}")
            }
            schedule(POLL_MS)
        }
    }

    // ── 签名计算 ─────────────────────────────────────────────────────────────

    private fun computeSignature(dirs: List<File>): String {
        val sb = StringBuilder()
        for (d in dirs) {
            if (!d.isDirectory) continue
            sb.append('[').append(d.absolutePath).append(']')
            val loose = File(d, "theme.json")
            if (loose.isFile) {
                sb.append("L:").append(loose.length()).append(':').append(loose.lastModified())
                appendAssetsSig(File(d, "assets"), sb)
            }
            val active = File(d, "active.txt")
            if (active.isFile) {
                sb.append("A:").append(active.length()).append(':').append(active.lastModified())
            }
            val children = d.listFiles() ?: continue
            for (f in children.sortedBy { it.name }) {
                if (f.isFile && f.name.endsWith(".hctheme.zip", ignoreCase = true)) {
                    sb.append("Z:").append(f.name).append(':').append(f.length()).append(':').append(f.lastModified())
                } else if (f.isDirectory && f.name != "assets" && !f.name.startsWith(".")) {
                    val pj = File(f, "theme.json")
                    if (pj.isFile) {
                        sb.append("D:").append(f.name).append(':').append(pj.length()).append(':').append(pj.lastModified())
                        appendAssetsSig(File(f, "assets"), sb)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun appendAssetsSig(assets: File?, sb: StringBuilder) {
        if (assets == null || !assets.isDirectory) return
        val stack = ArrayDeque<File>()
        stack.add(assets)
        var n = 0
        while (stack.isNotEmpty() && n < 128) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (f in children.sortedBy { it.name }) {
                if (f.name.startsWith(".")) continue
                if (f.isDirectory) {
                    stack.add(f)
                } else if (f.isFile) {
                    sb.append('a')
                        .append(f.relativeTo(assets).path.replace('\\', '/'))
                        .append(':').append(f.length()).append(':').append(f.lastModified())
                    n++
                }
            }
        }
    }

    // ── 加载 ────────────────────────────────────────────────────────────────

    private class HotResult(val theme: Theme?, val desc: String?, val invalid: String? = null)

    private fun loadHotPack(dirs: List<File>): HotResult {
        for (d in dirs) {
            if (!d.isDirectory) continue
            // 1. 散装 theme.json（优先级最高）
            if (File(d, "theme.json").isFile) {
                val pack = ThemePack.parseDirectory(d)
                    ?: return HotResult(null, null, "无效的散装主题（${d.absolutePath}/theme.json 解析失败）")
                return HotResult(pack.toTheme(), "loose:${d.absolutePath}")
            }
            // 2. active.txt 指定
            val activeFile = File(d, "active.txt")
            if (activeFile.isFile) {
                val name = runCatching {
                    activeFile.readText().trim().lineSequence().firstOrNull()?.trim().orEmpty()
                }.getOrDefault("")
                if (name.isNotEmpty() && !name.contains("..") && !name.startsWith("/")) {
                    parseTarget(File(d, name))?.let { return HotResult(it, "active:$name") }
                }
            }
            // 3. 取最新修改的 zip / 主题目录
            var best: File? = null
            var bestTime = Long.MIN_VALUE
            val children = d.listFiles() ?: continue
            for (f in children) {
                if (f.name.startsWith(".")) continue
                val isZip = f.isFile && f.name.endsWith(".hctheme.zip", ignoreCase = true)
                val isPackDir = f.isDirectory && f.name != "assets" && File(f, "theme.json").isFile
                if (!isZip && !isPackDir) continue
                val mt = if (isZip) f.lastModified() else packDirMtime(f)
                if (mt > bestTime || (mt == bestTime && (best == null || f.name > best.name))) {
                    bestTime = mt
                    best = f
                }
            }
            if (best != null) {
                val theme = parseTarget(best)
                if (theme != null) return HotResult(theme, "${if (best.isDirectory) "dir" else "zip"}:${best.absolutePath}")
                return HotResult(null, null, "热加载主题包解析失败：${best.absolutePath}")
            }
        }
        return HotResult(null, null)
    }

    private fun packDirMtime(dir: File): Long {
        var mt = maxOf(dir.lastModified(), File(dir, "theme.json").lastModified())
        val assets = File(dir, "assets")
        if (assets.isDirectory) {
            val stack = ArrayDeque<File>()
            stack.add(assets)
            var n = 0
            while (stack.isNotEmpty() && n < 128) {
                val d = stack.removeLast()
                for (f in d.listFiles() ?: continue) {
                    if (f.name.startsWith(".")) continue
                    if (f.isDirectory) stack.add(f) else if (f.isFile) {
                        if (f.lastModified() > mt) mt = f.lastModified()
                        n++
                    }
                }
            }
        }
        return mt
    }

    private fun parseTarget(f: File): Theme? {
        if (!f.exists()) return null
        return try {
            if (f.isDirectory) ThemePack.parseDirectory(f)?.toTheme()
            else ThemePack.parse(f.readBytes())?.toTheme()
        } catch (t: Throwable) {
            Log.w(TAG, "HOT parse ${f.absolutePath} failed: ${t.message}")
            null
        }
    }
}
