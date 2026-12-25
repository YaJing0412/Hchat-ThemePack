# Hchat 主题包（hctheme）机制：使用与实现说明

> 本仓库基于 [`zifeiyu9921/Hchat-alt-entry`](https://github.com/zifeiyu9921/Hchat-alt-entry) 的 `alt-entry` 分支（基线 commit `43901a4a657d`）定制，**新增**了主题包（hctheme）机制。原有功能、Hook、脚本插件、文档均保持原样。

## 1. 是什么

「美化」从写死在代码里的颜色/圆角/玻璃参数，改成**主题包制**：一份 `.hctheme.json` 文件只描述样式参数（颜色、圆角、玻璃强度、描边、字号、间距），换风格时**新增/修改一个文件即可**，不需要改代码重新发版。

- 主题包只存**参数**：不存类名、资源 id、Hook、脚本，不含任何可执行内容（解析器强制）。
- token 的名称 / 类型 / 范围 / 默认值由代码内 `HchatTokenRegistry` 定义（44 个，唯一真源）；主题包只能给注册表里的 token 赋值。
- 内置两份主题：`Cover-Light`、`Cover-Dark`（`app/src/main/assets/themes/`），由 `Cover.png` 采样生成。

## 2. 设置入口

微信 → 模块设置页 →「实用功能」Tab →「美化」分组 → 顶部**主题**卡片 →「主题包」。

主题包页面（`HchatThemePackMiuixPage`）：

1. **当前使用**：浅色模式 / 深色模式当前主题；「恢复内置默认」清空选择。
2. **浅色模式主题** / **深色模式主题**：列出可用主题包（行尾标「使用中」），点击即应用。
3. **导入**：「从文件导入主题包」走系统文件选择器（SAF）。

选中后写入 `Hchat_theme_config`（`theme.pack.light` / `theme.pack.dark`），`HchatThemeStore` 监听 prefs → 重新解析 → Compose 状态更新；设置页与 B 端 Compose 叠加层在下一次读取时立即用上新色板，**无需重启微信**。

## 3. 导入主题包

- 方式 A：把 `.hctheme.json` 放到手机任意位置 → 主题页 →「从文件导入主题包」→ 选文件。
  校验通过后写到 `Hchat/themes/<id>.hctheme.json`（`HchatStorage.storageDir` 下），同一 `id` 覆盖旧文件。
- 方式 B：放进 `app/src/main/assets/themes/` 随模块发版（内置包，用户不可编辑）。

校验失败（不是合法 JSON / 未知顶层字段 / `schemaVersion` 不是 1 / `id` 或 `version` 非法 / 未知 `componentId` 或 `sceneId` / token 类型错误 / `extends` 缺失或成环）→ **不写入、Toast 出第一条 fatal 原因**；已选主题在解析时失败 → **回落内置默认**并记 `[Hchat:Theme]` 日志。超范围数值会被**钳制**并给出 warning（不拒装）。

## 4. 主题包格式速览

```json
{
  "format": "HchatTheme",
  "schemaVersion": 1,
  "id": "cover.light",
  "name": "Cover Light",
  "version": "1.0.0",
  "appearance": "light",
  "extends": "某父主题 id（可选，单继承，最大深度 4）",
  "tokens": { "...": "全局 token（L1）" },
  "components": { "widget.messageBubble": { "radiusBubble": 20 } },
  "scenes": { "chat": { "tokens": { "bubbleIn": "#EBEBEB" } } },
  "variants": { "light": { "tokens": {} }, "dark": { "tokens": {} } }
}
```

- 三层覆盖：全局 `tokens` → 组件级 `components.<componentId>` → 场景级 `scenes.<sceneId>.tokens|components`。
- 解析顺序（同一层内）：场景+组件 → 场景 → 组件 → 变体 → 全局；找不到回落注册表默认（按浅/深）。
- 完整 token 表与规则：`docs/theme/hctheme-design.md`（§2）。
- 示例：`docs/theme/examples/Cover-Light.hctheme.json`、`Cover-Dark.hctheme.json`；结构校验 Schema：`docs/theme/hctheme.schema.json`。

## 5. 代码结构

| 文件 | 作用 |
|---|---|
| `app/src/main/java/h/Hchat/ui/theme/HchatThemeValues.kt` | `HchatTokenValue`（Color/Number/Bool）、`HchatTokenSpec`、`parseHchatHexColor` |
| `.../ui/theme/HchatTokenRegistry.kt` | 47 个 token 注册表（名称/类型/范围/浅深默认值）、18 个 componentId、5 个 sceneId |
| `.../ui/theme/HchatThemePack.kt` | `HchatThemeAppearance`、`HchatSceneOverlay`、`HchatThemePack`、`HchatThemeReport`、`HchatThemeParseResult` |
| `.../ui/theme/HchatThemeParser.kt` | JSON → 模型（结构/类型/范围校验，未知字段拒绝，越界钳制告警） |
| `.../ui/theme/HchatThemeResolver.kt` | `extends` 链 + variants + 组件 + 场景合并 → `HchatTheme`（`color/dp/int/bool`） |
| `.../ui/theme/HchatThemeRepository.kt` | 内置 assets + 用户导入目录；`list / find / resolveTheme / importFromUri / deleteImported` |
| `.../ui/theme/HchatThemeStore.kt` | 进程级单例（`mutableStateOf`），`Hchat_theme_config` 读写，prefs 监听后重解析 |
| `.../ui/theme/LocalHchatTheme.kt` | `compositionLocalOf<HchatTheme>`；`hchatMiuixColors(isDark)`；`HchatTheme.toMiuixColors()` |
| `.../ui/miuix/HchatThemePackPage.kt` | 「主题包」设置页 + `HchatThemeImportBridge`（SAF 文件选择） |
| `.../ui/theme/HchatThemeBindings.kt` | token → 旧美化 prefs 键的绑定表 + `legacy` 段白名单 |
| `.../ui/theme/HchatThemeOverlay.kt` | 旧美化 prefs 的「主题视图」：读经过绑定表，写入仍落旧键（主题值不落盘） |

**已接入主题的消费点**

- `HchatMiuixTheme` → 设置页整体 Miuix 色板（accent / onAccent / page / surface / surfaceAlt / textPrimary / textSecondary / divider / strokeColor … 共 19 个字段）。
- `SettingsCard` 圆角 ← `radiusCard`（组件 `settings.card`）。
- 11 个 B 端 Compose 叠加层 / Dialog 的 `MiuixTheme(colors=…)` → 同一套 `hchatMiuixColors()`：悬浮底栏、长按菜单、悬浮顶栏（2 处）、快捷工具栏、自定义底栏、会话 Tab、群组快捷弹窗、编辑消息弹窗、群成员头衔弹窗、语音转发弹窗、脚本悬浮玻璃条。

**「主题 → 美化功能」的接线（v2 新增）**

`HchatStorage.preferences(context, name)` 会为 10 个「美化」配置文件包一层主题视图 `HchatThemeOverlayPrefs`，于是 15 个美化功能在**读取**旧配置时拿到的是主题算出来的值：

| 配置文件 | 主题绑定的键（token） |
|---|---|
| `Hchat_message_bubble_config` | 气泡圆角/模糊/折射/色散/底色透明度 ← `widget.messageBubble` 的 `radiusBubble`/`blurLevel`/`refractionLevel`/`dispersion`/`glassAlpha`；气泡文字色 `bubbleInText`；气泡上下间距 `bubbleGap`/`bubblePaddingV` |
| `Hchat_message_text_color_config` | 左/右 × 浅/深 4 个文字色 ← `bubbleInText`/`bubbleOutText`（按固定浅/深变体取） |
| `Hchat_home_text_color_config` | 首页标题/副标题 ← `textPrimary`/`textSecondary` |
| `Hchat_floating_chat_footer_config` | 玻璃/模糊/透明度/折射/色散/圆角（`widget.floatingFooter`）；长按菜单参数（`widget.contextMenu`） |
| `Hchat_floating_chat_topbar_config` | 玻璃/模糊/透明度/折射/色散/圆角（`widget.floatingTopBar`） |
| `Hchat_quick_toolbar_config` | 玻璃/模糊/透明度/折射/色散/圆角（`widget.quickToolbar`） |
| `Hchat_home_list_card_config` | 列表卡（`widget.homeListCard`）、菜单（`widget.contextMenu`）、头像卡（`widget.homeListCard.profile`）的对应 token |
| `Hchat_home_top_menu_config` | 首页右上角菜单（`widget.homeTopMenu`） |
| `Hchat_custom_bottom_bar_config` | 底栏玻璃/模糊 ← `glassEnabled`/`blurLevel`（`widget.floatingBottomBar`） |

**「什么都能改」的兜底：`legacy` 段**

主题包可以额外写 `"legacy": { "<旧配置文件名>": { "<键>": 值 } }`，直接覆盖 token 没抽出来的参数——边距、间距、内边距、图标尺寸、栏高，以及功能开关（`enable` / `message_bubble_liquid_enable` 等）。白名单见 `HchatThemeBindings.legacyAllowed`（只允许美化相关的 10 个配置文件）。

**优先级与回退**

- `override（用户亲手改过的键）> theme > 内置默认`：主题启用时会记下旧配置里各键的「基线」；旧键值一旦和基线不同（用户自己改了滑杆/开关），该键就由用户值生效。
- 切换主题（或恢复内置默认）时清空基线，重新开始。
- **主题值不写入旧键**：`edit()` 仍是旧配置文件本身，所以取消主题/恢复默认后，用户原来的美化设置原样还原。

**尚未接线的（下一步）**

- token 里的 `glassTint`/`glassRim`/`glassStrokeWidth`/`glassHighlight`/`glassShadow`/`bubbleTailRadius`/`strokeWidth`/`fontSize*`/`space*` 还没有具体消费点；
- 主题切换后，已在屏幕上的 View 类叠加层要等下一次 attach/resume 才会重读配置（未做主动广播刷新）；
- 主题页的 warning/`pendingCalibration` 展示、已导入包删除入口等。

## 6. 兼容性

- 主题选择只写 `Hchat_theme_config`（另把该 prefs 加进了配置备份列表 `HchatConfigBackup.prefsNames`）。
- **不写入、不删除任何 legacy prefs 键**：主题只包一层「读视图」（`HchatThemeOverlayPrefs`），旧配置里存的东西原样保留；取消主题即完全回到原行为。
- `Hchat_theme_config` 的键：`theme.pack.light`、`theme.pack.dark`（缺省 = 内置默认），以及 `theme.base.<prefs>|<key>`（主题启用时的旧值基线）。
- 同 id 的主题包：版本高者胜，版本相同以内置为准（用户导入的旧副本不会盖住模块自带的新版主题包）。

## 7. 云端构建

- `.github/workflows/hctheme-build.yml`：`push`（`main` 分支）或 `workflow_dispatch` 触发；JDK 21 + Gradle 缓存 + Android SDK（packages: platform-tools）→ 生成临时 keystore（满足 `app/build.gradle.kts` signingConfigs 的配置期 env 检查）→ `:app:assembleDebug` → 上传 artifact `hchat-theme-debug`（`app/build/outputs/apk/debug/*.apk`）。
- 版本号用临时号 `6.7.38-theme.${run_number}`、`versionCode = 800 + run_number`；签名是 AGP 自动生成的 **Android Debug** 证书（与官方 release 签名不同，仅作测试，覆盖安装前需卸载官方版）。
- 原仓库的 `android-single.yml` / `android-test.yml` 保留但未改动（它们依赖原仓库的 keystore secrets 与 run 号基线）。

## 8. 来源与致谢

- 工程源码基线：[`zifeiyu9921/Hchat-alt-entry`](https://github.com/zifeiyu9921/Hchat-alt-entry) 的 `alt-entry` 分支，commit `43901a4a657d327c0a49c8a1831ebde7088d023a`（初始提交完整保留其源码、`app/libs` 本地 AAR、`jniLibs`、`docs/`、`skills/`、`server/`、`LICENSE`）。
- 原项目作者与贡献者见原仓库；许可证为 MIT（`LICENSE`，Copyright (c) 2026 Hchat contributors），本仓库沿用不变。
- 本仓库新增：`h.Hchat.ui.theme` 主题包机制、`HchatThemePackPage` 设置页、`app/src/main/assets/themes/*.hctheme.json`、`.github/workflows/hctheme-build.yml`、`docs/theme/`。