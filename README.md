# Yu-Theme（com.yutheme）

微信界面主题美化 LSPosed 模块。**全新最小模块**：不包含旧 Hchat 的任何功能 / 设置界面，只做微信界面主题。

- 包名 / applicationId：`com.yutheme`；入口：`com.yutheme.ThemeEntry`
- 旧模块 `h.Hchat` / Weave 请停用，LSPosed 只勾选本模块 + 微信
- 当前版本内置主题：**VisionGlass**（暖灰玻璃）、**Aurora 极光**（粉彩渐变，取色自 Figma 参考稿）

## 文档

| 文档 | 内容 |
|---|---|
| [docs/01-功能实现说明.md](docs/01-功能实现说明.md) | 架构、启动时序、主题数据流、各核心模块实现、防回弹/还原机制、性能与限制 |
| [docs/02-主题制作指南.md](docs/02-主题制作指南.md) | 主题包结构、热加载工作流、token 速查表、壁纸与可读性、从零制作步骤、FAQ |

## 特性一览

- **分组件精准接管**（参考 Weave 底层思路）：不做全局 `View.setBackground*` / `setTranslationY` Hook，不每帧全树狂扫。
- **轻量哨兵防回弹**（参考 DXWeChat）：被改过的关键控件挂 `TransparentSentinelDrawable` / `LockedTransparentPaint`，`OnPreDrawListener` 每帧 O(1) 检查，微信刷回底色时绘制前拉回。
- **全页面透明**：首页 4 Tab（消息 / 通讯录 / 发现 / 我）、聊天页（独立 + 内嵌）、设置 / 资料 / 朋友圈等二级页统一壁纸 + 可读底衬；支付 / 扫码 / 相机 / 网页 / 小程序等高风险页面严格排除。
- **独立悬浮胶囊底栏**：复用原生 4 Tab 图标 / 文字 / 角标与点击逻辑，进聊天由滑层自然遮盖，退出第 1 帧即露出（0 延迟）。
- **`+` 号菜单毛玻璃**：与底栏胶囊同一套 `FloatingGlassPopupDrawable`（壁纸按宿主全屏坐标对齐）。
- **原生状态可还原**：脏标记备份 background / alpha / visibility / textColors / actionBarPrimary / Canvas 画笔 / 分割线，并锁 padding 与 dividerHeight；关闭总开关干净还原微信原生界面。
- **主题包制 + 免装包热加载**：主题 = `.hctheme.zip` 或散装目录；放入微信外置目录即实时生效，做主题不用构建 APK。

## 主题包与热加载（速查）

```
主题包目录 / zip 根目录：
  theme.json                         # format=HchatTheme, schemaVersion=1, tokens / assets
  assets/backgrounds/chat_bg.jpg     # 壁纸（预烘焙，1080x2340 建议）
```

| 用途 | 路径 / 做法 |
|---|---|
| 微信热加载（优先级最高，1~2 秒自动生效） | `/sdcard/Android/data/com.tencent.mm/files/YuTheme/`：放 `theme.json` + `assets/`（散装）、`*.hctheme.zip` 或 `<目录>/theme.json`；可选用 `active.txt` 指定文件名 |
| 模块 App 免导入目录 | `/sdcard/Android/data/com.yutheme/files/themes/*.hctheme.zip`：在 App 列表直接点选 |
| 模块 App 导入 | `＋ 导入主题包`（SAF 选择 `.hctheme.zip`，≤600KB） |
| 内置主题 | `app/src/main/assets/themes/*.hctheme.zip`（无需改代码，`ThemeStore` 自动扫描） |
| 热加载日志 | `adb logcat -s YuTheme:I | grep HOT` |

详细字段与 token 见 [docs/02-主题制作指南.md](docs/02-主题制作指南.md)。

## 代码地图

| 路径 | 作用 |
|---|---|
| `app/src/main/java/com/yutheme/ThemeEntry.kt` | LSPosed 入口（只注入微信主进程） |
| `core/ThemeEngine.kt` | 配置监听、主题加载、会话快照、Activity 生命周期调度、热主题优先逻辑 |
| `core/HotThemeWatcher.kt` | 微信外置目录热加载监听（签名比对 + 后台解析） |
| `core/PageScope.kt` | 页面接管范围判定（黑名单排除 + 安全页识别） |
| `core/GuardRegistry.kt` | 哨兵登记表 + PreDraw 快/慢路径 + 层级监听 |
| `core/ViewStateBackup.kt` | 脏标记备份与还原（含 padding / 画笔 / 顶栏背景） |
| `core/PageBackdropModule.kt` | 窗口壁纸、FrostedContentView 关磨砂、系统栏透明、ActionBarContainer |
| `core/HomePagesModule.kt` | 全局页面与首页 4 Tab 净化、列表复用 Hook、遮罩隐藏 |
| `core/ChatPageModule.kt` | 独立/内嵌聊天页接管、ChatFooter、输入框描边 |
| `core/FloatingBottomBarModule.kt` | 独立悬浮胶囊底栏（复用原生 4 Tab） |
| `core/PopupMenuModule.kt` | 右上角 `+` 号菜单毛玻璃 |
| `core/ListSurfaceHelper.kt` | 中性底板识别与列表行净化规则 |
| `core/TextStyler.kt` | 4 类文字控件对比度映射 |
| `core/Drawables.kt` | 哨兵 Drawable / 锁定画笔 / 壁纸与毛玻璃 Drawable |
| `theme/ThemePack.kt` | 主题包解析（zip / 散装目录）+ token 读取 + 默认值 |
| `theme/ThemeSession.kt` | 一次主题加载的运行时快照（颜色 / dp / 壁纸 Bitmap） |
| `theme/VisionGlassBuiltin.kt` | VisionGlass 内置 zip 的 base64 兜底（由 `design/visionglass/build_visionglass.py` 生成） |
| `bridge/` | 模块 App ↔ 微信进程显式有序广播桥 |
| `ui/MainActivity.kt` | 模块界面（纯原生 View） |
| `ui/ThemeStore.kt` | 主题仓库（内置 assets + 内部/外部目录 + 导入/删除 + 通知） |
| `design/visionglass/`、`design/aurora/` | 内置主题源文件与生成脚本（构建期依赖 Pillow） |
| `docs/` | 文档（见上） |

## 构建

- 本地：`_tmp_impl/build_local.sh <tag>`（JDK 21 + gradle 9.7.1 + Android SDK 37）→ `apk/Yu-Theme-<tag>-local-debug.apk`
- 重新生成 Aurora 主题包：`python design/aurora/build_aurora.py`（需 Pillow）
- 重新生成 VisionGlass 主题包：`python design/visionglass/build_visionglass.py`（会同时重写 `VisionGlassBuiltin.kt`）
- 调试 APK 约 2.8MB

## 许可

沿用上游 MIT LICENSE（Copyright (c) 2026 Hchat contributors）。
