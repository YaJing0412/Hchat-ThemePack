package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.ui.theme.formatHchatHexColor
import h.Hchat.ui.theme.parseHchatHexColor
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import h.Hchat.ui.theme.HchatThemeAppearance
import h.Hchat.ui.theme.HchatThemeEntry
import h.Hchat.ui.theme.HchatThemeRepository
import h.Hchat.ui.theme.HchatThemeSource
import h.Hchat.ui.theme.HchatThemeStore
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 主题包设置页：选择浅色/深色模式使用的主题包（内置 Cover Light / Cover Dark + 用户导入）。
 * 选中后立即写入 `Hchat_theme_config`，[HchatThemeStore] 重新解析并触发界面重组，无需重启微信。
 */
@Composable
internal fun HchatThemePackMiuixPage(
    context: Context,
    onBack: () -> Unit
) {
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    var reload by remember { mutableStateOf(0) }
    val entries = remember(reload) { HchatThemeRepository.list(context) }
    val lightTheme = HchatThemeStore.current(context, false)
    val darkTheme = HchatThemeStore.current(context, true)
    val selectedLight = HchatThemeStore.selectedPackId(context, false)
    val selectedDark = HchatThemeStore.selectedPackId(context, true)
    val activity = context as? Activity
    var showEditor by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("我的主题") }
    val draftColors = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(showEditor) {
        if (showEditor) listState.animateScrollToItem(1)
    }
    fun openEditor() {
        val theme = HchatThemeStore.current(context, false)
        draftName = "我的主题"
        draftColors.clear()
        for ((key, _) in EDITABLE_COLORS) {
            draftColors[key] = formatHchatHexColor(theme.color(key))
        }
        showEditor = true
    }

    PageScaffold(
        title = "主题包",
        largeTitle = "主题包",
        scrollBehavior = scrollBehavior,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 84.dp
            )
        ) {
            item { SmallTitle(text = "当前使用") }
            item {
                SettingsCard {
                    InfoRow(label = "浅色模式", value = lightTheme.displayName)
                    InsetDivider()
                    InfoRow(label = "深色模式", value = darkTheme.displayName)
                    InsetDivider()
                    InfoRow(label = "生效范围", value = "气泡 / 聊天背景 / 输入栏 / 顶栏 / 工具栏 / 底栏图标")
                    InsetDivider()
                    ActionRow(
                        title = "恢复内置默认",
                        summary = "清除已选主题包，回到内置默认观感"
                    ) {
                        HchatThemeStore.select(context, false, null)
                        HchatThemeStore.select(context, true, null)
                        Toast.makeText(context, "已恢复内置默认主题", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            if (showEditor) {
                item {
                    SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "新建自定义主题")
                }
                item {
                    SettingsCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            ThemeEditorField("主题名称", draftName) { draftName = it }
                            EDITABLE_COLORS.forEach { (key, label) ->
                                ThemeEditorField(label, draftColors[key] ?: "") { draftColors[key] = it }
                            }
                            ThemeMiniPreview(draftColors)
                        }
                    }
                }
                item {
                    SettingsCard {
                        ActionRow(
                            title = "保存并应用（浅色模式）",
                            summary = "保存为已导入主题包，之后可继续导出分享"
                        ) {
                            val base = entries.firstOrNull { it.id == "visionglass" } ?: entries.firstOrNull()
                            val result = HchatThemeRepository.createCustomTheme(
                                context, base, draftName, draftColors.toMap()
                            )
                            if (result.ok && result.id != null) {
                                HchatThemeStore.select(context, false, result.id)
                                showEditor = false
                                reload += 1
                            }
                            Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                        }
                        InsetDivider()
                        ActionRow(title = "取消", summary = "放弃这次编辑") { showEditor = false }
                    }
                }
            }

            item {
                SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "浅色模式主题")
            }
            item {
                val list = entries.filter { it.appearance != HchatThemeAppearance.DARK }
                if (list.isEmpty()) {
                    SettingsCard { InfoRow(label = "暂无可用主题", value = "") }
                } else {
                    SettingsCard {
                        list.forEachIndexed { index, entry ->
                            if (index > 0) InsetDivider()
                            ActionRow(
                                title = entry.name + if (entry.id == selectedLight) "（使用中）" else "",
                                summary = themePackSummary(entry)
                            ) {
                                HchatThemeStore.select(context, false, entry.id)
                                Toast.makeText(context, "浅色模式已应用「${entry.name}」", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }

            item {
                SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "深色模式主题")
            }
            item {
                val list = entries.filter { it.appearance != HchatThemeAppearance.LIGHT }
                if (list.isEmpty()) {
                    SettingsCard { InfoRow(label = "暂无可用主题", value = "") }
                } else {
                    SettingsCard {
                        list.forEachIndexed { index, entry ->
                            if (index > 0) InsetDivider()
                            ActionRow(
                                title = entry.name + if (entry.id == selectedDark) "（使用中）" else "",
                                summary = themePackSummary(entry)
                            ) {
                                HchatThemeStore.select(context, true, entry.id)
                                Toast.makeText(context, "深色模式已应用「${entry.name}」", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }

            item {
                SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "自定义")
            }
            item {
                SettingsCard {
                    ActionRow(
                        title = "新建自定义主题",
                        summary = "改颜色生成自己的主题包（基于 VisionGlass），带预览"
                    ) { openEditor() }
                }
            }

            item {
                SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "导入")
            }
            item {
                SettingsCard {
                    ActionRow(
                        title = "从文件导入主题包",
                        summary = "选择 .hctheme.zip / .hctheme.json 文件，校验通过后保存到 Hchat/themes"
                    ) {
                        if (activity == null) {
                            Toast.makeText(context, "当前页面无法打开文件管理器", Toast.LENGTH_SHORT).show()
                        } else {
                            HchatThemeImportBridge.launchImport(activity) {
                                reload += 1
                            }
                        }
                    }
                    InsetDivider()
                    InfoRow(label = "格式", value = "HchatTheme · schemaVersion 1")
                }
            }

            item {
                SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "导出")
            }
            item {
                val lightEntry = entries.firstOrNull { it.id == selectedLight }
                val darkEntry = entries.firstOrNull { it.id == selectedDark }
                SettingsCard {
                    ActionRow(
                        title = "导出浅色模式主题",
                        summary = lightEntry?.let { "${it.name} · ${HchatThemeRepository.exportFileName(it)}" }
                            ?: "当前是内置默认，先选一个浅色主题再导出"
                    ) {
                        launchExport(context, activity, lightEntry)
                    }
                    InsetDivider()
                    ActionRow(
                        title = "导出深色模式主题",
                        summary = darkEntry?.let { "${it.name} · ${HchatThemeRepository.exportFileName(it)}" }
                            ?: "当前是内置默认，先选一个深色主题再导出"
                    ) {
                        launchExport(context, activity, darkEntry)
                    }
                }
            }
        }
    }
}

private val EDITABLE_COLORS = linkedMapOf(
    "accent" to "强调色（按钮 / 选中）",
    "page" to "页面背景",
    "textPrimary" to "主文字色",
    "bubbleOut" to "右侧气泡底色",
    "bubbleOutText" to "右侧气泡文字",
    "bubbleIn" to "左侧气泡底色",
    "bubbleInText" to "左侧气泡文字"
)

@Composable
private fun ThemeEditorField(label: String, value: String, onValueChange: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(
            text = label,
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 6.dp)
        )
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MiuixTheme.colorScheme.secondaryVariant)
                .border(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

private fun previewColor(hex: String): Color = try {
    Color(parseHchatHexColor(hex.trim()))
} catch (_: Throwable) {
    Color(0xFF888888)
}

@Composable
private fun ThemeMiniPreview(colors: Map<String, String>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(previewColor(colors["page"] ?: "#FAFAFA"))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(previewColor(colors["bubbleIn"] ?: "#FFFFFF"))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text("对方消息", color = previewColor(colors["bubbleInText"] ?: "#1C1C1E"), fontSize = 13.sp)
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(previewColor(colors["bubbleOut"] ?: "#19B94D"))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text("我的消息", color = previewColor(colors["bubbleOutText"] ?: "#FFFFFF"), fontSize = 13.sp)
        }
    }
}

private fun launchExport(context: Context, activity: Activity?, entry: HchatThemeEntry?) {
    when {
        entry == null -> Toast.makeText(context, "先在对应模式应用一个主题包再导出", Toast.LENGTH_SHORT).show()
        activity == null -> Toast.makeText(context, "当前页面无法打开文件管理器", Toast.LENGTH_SHORT).show()
        else -> HchatThemeImportBridge.launchExport(activity, entry) { }
    }
}

private fun themePackSummary(entry: HchatThemeEntry): String {
    val appearance = when (entry.appearance) {
        HchatThemeAppearance.LIGHT -> "浅色"
        HchatThemeAppearance.DARK -> "深色"
        HchatThemeAppearance.BOTH -> "浅/深"
    }
    val source = when (entry.source) {
        HchatThemeSource.BUILTIN -> "内置"
        HchatThemeSource.IMPORTED -> "已导入"
    }
    return "v${entry.version} · $appearance · $source"
}

/** 选文件导入 / 导出主题包（SAF），复用现有 ConfigImportExportBridge 的 onActivityResult 挂钩方式。 */
internal object HchatThemeImportBridge {

    private const val REQUEST_CODE_IMPORT = 0x48435448
    private const val REQUEST_CODE_EXPORT = 0x48435449

    private val hookedClasses = HashSet<Class<*>>()
    private var currentActivity: Activity? = null
    private var callback: ((Boolean) -> Unit)? = null
    private var pendingExportBytes: ByteArray? = null

    @Synchronized
    fun launchImport(activity: Activity, onDone: (Boolean) -> Unit) {
        currentActivity = activity
        callback = onDone
        pendingExportBytes = null
        hookActivityResult(activity.javaClass)
        hookActivityResult(Activity::class.java)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.preferSystemDocumentsUi(activity)
        try {
            activity.startActivityForResult(intent, REQUEST_CODE_IMPORT)
        } catch (_: Throwable) {
            callback = null
            Toast.makeText(activity, "当前系统不支持选择文件", Toast.LENGTH_SHORT).show()
        }
    }

    @Synchronized
    fun launchExport(activity: Activity, entry: HchatThemeEntry, onDone: (Boolean) -> Unit) {
        val bytes = HchatThemeRepository.readRawBytes(activity, entry)
        if (bytes == null || bytes.isEmpty()) {
            Toast.makeText(activity, "读取主题包失败", Toast.LENGTH_SHORT).show()
            return
        }
        currentActivity = activity
        callback = onDone
        pendingExportBytes = bytes
        hookActivityResult(activity.javaClass)
        hookActivityResult(Activity::class.java)
        val isZip = entry.fileName.endsWith(".zip")
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (isZip) "application/zip" else "application/json"
            putExtra(Intent.EXTRA_TITLE, HchatThemeRepository.exportFileName(entry))
        }.preferSystemDocumentsUi(activity)
        try {
            activity.startActivityForResult(intent, REQUEST_CODE_EXPORT)
        } catch (_: Throwable) {
            pendingExportBytes = null
            callback = null
            Toast.makeText(activity, "当前系统不支持保存文件", Toast.LENGTH_SHORT).show()
        }
    }

    @Synchronized
    private fun hookActivityResult(clazz: Class<*>) {
        if (hookedClasses.contains(clazz)) return
        try {
            XposedBridge.hookAllMethods(clazz, "onActivityResult", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val requestCode = param.args.getOrNull(0) as? Int ?: return
                    if (requestCode != REQUEST_CODE_IMPORT && requestCode != REQUEST_CODE_EXPORT) return
                    val activity = currentActivity ?: return
                    val resultCode = param.args.getOrNull(1) as? Int ?: return
                    if (resultCode != Activity.RESULT_OK) {
                        finish(false)
                        return
                    }
                    val uri = (param.args.getOrNull(2) as? Intent)?.data ?: return
                    if (requestCode == REQUEST_CODE_IMPORT) {
                        val result = HchatThemeRepository.importFromUri(activity, uri)
                        Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                        finish(result.ok)
                    } else {
                        val bytes = pendingExportBytes
                        pendingExportBytes = null
                        val ok = bytes != null && try {
                            val out = activity.contentResolver.openOutputStream(uri)
                                ?: throw IllegalStateException("无法打开输出流")
                            out.use { it.write(bytes) }
                            true
                        } catch (_: Throwable) {
                            false
                        }
                        Toast.makeText(
                            activity,
                            if (ok) "已导出主题包" else "导出失败",
                            Toast.LENGTH_LONG
                        ).show()
                        finish(ok)
                    }
                }
            })
            hookedClasses.add(clazz)
        } catch (_: Throwable) {
        }
    }

    private fun finish(ok: Boolean) {
        val done = callback
        callback = null
        currentActivity = null
        pendingExportBytes = null
        done?.invoke(ok)
    }
}