package com.yutheme.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.yutheme.R

/**
 * 全新模块界面（纯原生 View，不沿用旧 Hchat 的任何页面/Compose/Miuix）。
 * 只有三件事：开关主题、选主题包、导入/删除主题包。
 */
class MainActivity : Activity() {
    private lateinit var content: LinearLayout

    private val ink = Color.parseColor("#1C1C1E")
    private val ink2 = Color.parseColor("#8C1C1C1E")
    private val accent = Color.parseColor("#19B94D")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        runCatching {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(Color.TRANSPARENT)
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(28))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#C9C2B9"), Color.parseColor("#A39C93"), Color.parseColor("#8B857D"))
            )
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(dp(16), bars.top + dp(16), dp(16), bars.bottom + dp(28))
                insets
            }
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized) {
            render()
            // 外部热加载目录可能刚被塞入新 zip：重新推一次配置，让微信进程强制重读当前主题
            ThemeStore.refresh(this)
        }
    }

    private fun render() {
        content.removeAllViews()
        val ctx = this

        // 标题
        content.addView(TextView(ctx).apply {
            text = "Yu-Theme"
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            setPadding(dp(4), dp(4), 0, dp(2))
        })
        content.addView(TextView(ctx).apply {
            text = "微信界面主题 · 新主题层（com.yutheme）"
            textSize = 13f
            setTextColor(ink2)
            setPadding(dp(4), 0, 0, dp(16))
        })

        // 启用开关
        val enabled = ThemeStore.isEnabled(ctx)
        val switchCard = card()
        val switchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switchTexts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        switchTexts.addView(label("启用主题", 17f, ink, true))
        switchTexts.addView(label("开关实时生效，关闭后自动还原微信原生界面", 12f, ink2, false))
        switchRow.addView(switchTexts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(ctx).apply {
            isChecked = enabled
            setOnCheckedChangeListener { _, checked ->
                if (checked != ThemeStore.isEnabled(ctx)) {
                    ThemeStore.setEnabled(ctx, checked)
                    Toast.makeText(ctx, if (checked) "主题已启用" else "主题已关闭", Toast.LENGTH_SHORT).show()
                }
            }
        }
        switchRow.addView(sw)
        switchCard.addView(switchRow)
        content.addView(switchCard)

        // 主题包列表
        content.addView(sectionTitle("主题包"))
        val selected = ThemeStore.selectedId(ctx)
        val themes = ThemeStore.list(ctx)
        if (themes.isEmpty()) {
            content.addView(card().apply { addView(label("没有可用主题", 14f, ink2, false)) })
        }
        for (info in themes) {
            content.addView(themeRow(info, selected == info.id))
        }

        // 导入按钮
        content.addView(TextView(ctx).apply {
            text = "＋ 导入主题包（.hctheme.zip）"
            textSize = 15f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(accent)
            }
            setOnClickListener { pickThemeFile() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })

        // 热加载说明
        content.addView(sectionTitle("热加载（免构建 APK）"))
        content.addView(card().apply {
            addView(label(
                "微信免装包热目录（优先级最高，改完即生效）：\n" +
                    "/sdcard/Android/data/com.tencent.mm/files/YuTheme/\n" +
                    "  · 放 theme.json + assets/（散装，推荐调试）\n" +
                    "  · 或 *.hctheme.zip / <目录>/theme.json\n" +
                    "  · 或用 active.txt 指定要加载的文件名\n\n" +
                    "本应用免导入目录（在这里的 zip 会自动出现在上方列表）：\n" +
                    "/sdcard/Android/data/com.yutheme/files/themes/",
                13f, ink2, false
            ))
        })

        // 使用说明
        content.addView(sectionTitle("使用说明"))
        content.addView(card().apply {
            addView(label(
                "1. 在 LSPosed 里启用 Yu-Theme（com.yutheme），作用域勾选「微信」；旧模块 h.Hchat / Weave 请关闭，避免冲突\n" +
                    "2. 首次启用请强行停止并重开微信；此后开关、切主题与覆盖导入均实时生效\n" +
                    "3. 覆盖范围：首页 4 Tab（消息 / 通讯录 / 发现 / 我）、聊天页与主设置页；不触碰支付、扫一扫、相机与小程序\n" +
                    "4. 主题包 = zip（根目录 theme.json + assets/backgrounds/chat_bg.jpg），大小 ≤ 600KB\n" +
                    "5. 架构对齐 Weave：分页面/分组件精准接管，独立悬浮胶囊底栏复用原生 4 Tab，保留原生聊天气泡\n" +
                    "6. 仅提供界面主题能力，不含任何多余功能或第三方依赖",
                13f, ink2, false
            ))
        })

        content.addView(TextView(ctx).apply {
            text = "主题引擎：Weave 分组件精准接管 · 独立悬浮底栏 · 预烘焙壁纸 · 原生状态可还原"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#B31C1C1E"))
            setPadding(0, dp(18), 0, 0)
        })
    }

    private fun themeRow(info: ThemeStore.ThemeInfo, active: Boolean): View {
        val c = card(active)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // 左侧预览色块
        val swatch = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(info.background, info.bubbleOut, info.accent)
            ).apply {
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x66FFFFFF)
            }
        }
        row.addView(swatch, LinearLayout.LayoutParams(dp(46), dp(46)).apply { rightMargin = dp(12) })

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(label(info.name, 17f, ink, true))
        titleRow.addView(TextView(this).apply {
            text = "  ${if (info.builtin) "内置" else "已导入"} · v${info.version}"
            textSize = 11f
            setTextColor(ink2)
        })
        texts.addView(titleRow)
        texts.addView(TextView(this).apply {
            text = info.description.ifBlank { "自定义主题" }
            textSize = 12f
            setTextColor(ink2)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (!info.builtin) {
            row.addView(TextView(this).apply {
                text = "删除"
                textSize = 12f
                setTextColor(Color.parseColor("#C0392B"))
                setPadding(dp(8), dp(8), dp(4), dp(8))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("删除主题")
                        .setMessage("确定删除「${info.name}」？")
                        .setPositiveButton("删除") { _, _ ->
                            ThemeStore.delete(this@MainActivity, info.id)
                            render()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            })
        }
        row.addView(TextView(this).apply {
            text = if (active) "使用中" else "使用"
            textSize = 13f
            setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (active) accent else ink2)
            setPadding(dp(10), dp(8), dp(2), dp(8))
        })
        c.addView(row)
        c.setOnClickListener {
            if (ThemeStore.selectedId(this) != info.id) {
                ThemeStore.select(this, info.id)
                Toast.makeText(this, "已切换：${info.name}", Toast.LENGTH_SHORT).show()
                render()
            }
        }
        return c
    }

    private fun pickThemeFile() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream", "application/json"))
            }
            startActivityForResult(intent, REQ_IMPORT)
        } catch (t: Throwable) {
            Toast.makeText(this, "无法打开文件选择器：${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            val res = ThemeStore.importFromUri(this, uri)
            Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
            if (res.ok && res.id != null) {
                ThemeStore.select(this, res.id)
                render()
            }
        }
    }

    private fun card(active: Boolean = false): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(0xD9FFFFFF.toInt())
                setStroke(dp(if (active) 2 else 1), if (active) accent else 0x80FFFFFF.toInt())
            }
            elevation = dp(2).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
    }

    private fun sectionTitle(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#991C1C1E"))
            setPadding(dp(6), dp(12), 0, dp(6))
        }
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1f)
        }
    }

    companion object {
        private const val REQ_IMPORT = 1001
    }
}
