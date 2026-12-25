package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import h.Hchat.ui.theme.HchatThemeAppearance
import h.Hchat.ui.theme.HchatThemeEntry
import h.Hchat.ui.theme.HchatThemeRepository
import h.Hchat.ui.theme.HchatThemeSource
import h.Hchat.ui.theme.HchatThemeStore
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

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
        }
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

/** 选文件导入主题包（SAF），复用现有 ConfigImportExportBridge 的 onActivityResult 挂钩方式。 */
internal object HchatThemeImportBridge {

    private const val REQUEST_CODE = 0x48435448

    private val hookedClasses = HashSet<Class<*>>()
    private var currentActivity: Activity? = null
    private var callback: ((Boolean) -> Unit)? = null

    @Synchronized
    fun launchImport(activity: Activity, onDone: (Boolean) -> Unit) {
        currentActivity = activity
        callback = onDone
        hookActivityResult(activity.javaClass)
        hookActivityResult(Activity::class.java)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.preferSystemDocumentsUi(activity)
        try {
            activity.startActivityForResult(intent, REQUEST_CODE)
        } catch (_: Throwable) {
            callback = null
            Toast.makeText(activity, "当前系统不支持选择文件", Toast.LENGTH_SHORT).show()
        }
    }

    @Synchronized
    private fun hookActivityResult(clazz: Class<*>) {
        if (hookedClasses.contains(clazz)) return
        try {
            XposedBridge.hookAllMethods(clazz, "onActivityResult", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val requestCode = param.args.getOrNull(0) as? Int ?: return
                    if (requestCode != REQUEST_CODE) return
                    val activity = currentActivity ?: return
                    val resultCode = param.args.getOrNull(1) as? Int ?: return
                    if (resultCode != Activity.RESULT_OK) {
                        callback?.invoke(false)
                        callback = null
                        currentActivity = null
                        return
                    }
                    val data = param.args.getOrNull(2) as? Intent ?: return
                    val uri = data.data ?: return
                    val result = HchatThemeRepository.importFromUri(activity, uri)
                    Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                    val done = callback
                    callback = null
                    currentActivity = null
                    done?.invoke(result.ok)
                }
            })
            hookedClasses.add(clazz)
        } catch (_: Throwable) {
        }
    }
}