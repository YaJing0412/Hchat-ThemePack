# Yu-Theme（com.yutheme）

微信界面主题美化 LSPosed 模块。**全新最小模块**：不再包含旧 Hchat 的任何功能 / 设置界面，只做界面主题。

- 新版包名 / applicationId：`com.yutheme`
- 模块入口：`com.yutheme.ThemeEntry`
- 旧模块 `h.Hchat` 已从本仓库移除，真机上请停用（或卸载），LSPosed 只勾选本模块 + 微信

## 实现思路（参考 Weave 的底层做法）

Weave 本身是闭源商业模块（R8 混淆 + license/native 校验，无源码），无法直接复用其代码或主题文件；
本项目的主题引擎按其**反汇编出来的底层逻辑**重写：

1. **不扫全树清白底、不每帧守护**，改为「页面/控件级 Hook + 状态标记」：
   - 往页面容器 `com.tencent.mm.ui.FrostedContentView` 第 0 层插背景 View（`ThemeBackgroundView`，铺主题壁纸）；
   - Hook `FrostedContentView.setFrostedColor(int)` 强制透明，微信自己的磨砂底色不再盖住背景层；
   - Hook `ActionBarContainer` / `LauncherUIBottomTabView` / `ChatFooter` 等背景，直接替换为
     `GlassBarDrawable`（对应位置壁纸切片 + 半透明主题玻璃 + 高光/描边）；
   - Hook `View.setBackground*`：对被标记为「透明容器 / 列表行 / 顶底栏」的 View，
     微信再怎么刷白底、置空都被挡下并强制主题背景 —— 这是不闪屏的关键；
2. **列表行事件驱动**：`View.onAttachedToWindow` / `ListView` / `RecyclerView` 的 `onLayout` 时套玻璃卡
   （`GlassCardDrawable`，圆角 + 渐变 + 描边），同时清理行内盖住整行的白底；
3. **真 GPU 模糊**：API 31+ 背景层 `RenderEffect.createBlurEffect` 高斯模糊；玻璃条画对应位置壁纸切片；
4. **聊天气泡**：微信 8.0.80 气泡文本是 `MMNeat7extView`（继承 `NeatTextView`，直接继承 `View`），
   Hook 其背景设置 → 换成主题色 `BubbleDrawable`（右绿白字 / 左白黑字），并用
   `setTextColor` + 内部 `getWrappedTextView()` 同步文字颜色。

## 主题包（`.hctheme.zip`）

```
visionglass.hctheme.zip
├── theme.json          # format=HchatTheme, schemaVersion=1, tokens / assets
└── assets/             # 背景图等资源（assets/backgrounds/chat_bg.jpg）
```

核心 token（缺省落 `ThemeDefaults`）：

| token | 作用 | 默认 |
|---|---|---|
| `backdropCard` | 列表卡片底色 | `#99FFFFFF` |
| `backdropBar` | 顶栏 / 底栏 / 输入栏玻璃底色 | `#CCFFFFFF` |
| `backdropFallback` | 无背景图时的兜底底色 | `#FF9E968E` |
| `radiusCard` / `radiusBar` / `radiusBubble` | 卡片 / 玻璃条 / 气泡圆角(dp) | 28 / 24 / 14 |
| `cardInset` / `cardGap` | 列表卡片左右内缩 / 行间距(dp) | 10 / 8 |
| `bubbleIn` / `bubbleOut` | 收到 / 发出气泡底色 | `#E6FFFFFF` / `#FF19B94D` |
| `bubbleInText` / `bubbleOutText` | 收到 / 发出气泡文字色 | `#FF1C1C1E` / `#FFFFFFFF` |
| `bubblePaddingH` / `bubblePaddingV` | 气泡内边距(dp) | 12 / 8 |
| `glassBlur` / `wallpaperBlur` | 玻璃条 / 壁纸 RenderEffect 模糊半径(dp) | 14 / 4 |
| `accent` / `textPrimary` / `textSecondary` / `divider` / `glassRim` | 通用色 | 见 `ThemeDefaults` |

- 内置主题 **VisionGlass** 由 `design/visionglass/build_visionglass.py` 生成：
  `assets/themes/visionglass.hctheme.zip` + 兜底 base64 常量 `VisionGlassBuiltin.kt`（模块 APK 被隐藏应用
  策略屏蔽、取不到 assets 时仍可用）。
- 模块 App（`com.yutheme`）里可：开关主题、切换主题包、导入 `.hctheme.zip`（≤600KB）、删除已导入主题。
  模块 App 与微信进程内的 Hook 通过**显式有序广播**通信（微信没有 `QUERY_ALL_PACKAGES`，
  ContentProvider 会被 Android 11+ 包可见性拦截）：`com.yutheme.bridge.ConfigReceiver`。

## 代码地图

| 路径 | 作用 |
|---|---|
| `app/src/main/java/com/yutheme/ThemeEntry.kt` | LSPosed 入口（只注入微信主进程） |
| `core/ThemeEngine.kt` | 配置监听、主题包加载、会话快照 |
| `core/PageDecorator.kt` | 页面装饰：插背景层、顶底栏/输入栏、容器清底、调试 dump |
| `core/ViewHooks.kt` | 全局 View Hook：setBackground* / attach / layout / setVisibility / 文字色 |
| `core/RowStyler.kt` | 列表行玻璃卡片、提示行透明、胶囊行保护、header 处理 |
| `core/BubbleStyler.kt` | 聊天气泡替换 + 方向判断 + 文字颜色 |
| `core/Drawables.kt` | `WallpaperPainter` / `GlassCardDrawable` / `GlassBarDrawable` / `BubbleDrawable` 等 |
| `theme/ThemePack.kt` | 主题包解析 + token 读取 + 默认值 |
| `ui/MainActivity.kt` | 新模块界面（原生 View，无 Compose/Miuix/旧 Hchat 界面） |
| `bridge/ConfigReceiver.kt` | 模块 App 侧广播应答（给微信进程发配置/主题 zip） |

## 使用

1. 安装 APK → LSPosed 启用 **Yu-Theme（com.yutheme）**，作用域勾选**微信**；
   停用旧模块 `h.Hchat` / `Weave` / `kmeext` 等（避免同时改同一个视图树）。
2. 强行停止微信并重新打开即生效（默认 VisionGlass）。
3. 自定义：打开 Yu-Theme App 切换主题 / 导入 `.hctheme.zip`；切换实时生效，关闭总开关后需重启微信恢复原生界面。

## 构建

- 本地：`_tmp_impl/build_local.sh <tag>`（JDK 21 + gradle 9.7.1 + android-sdk 37，增量约 15~30s）
- CI：`.github/workflows/yutheme-build.yml`（push main 的 `design/**` 或 `assets/themes/**` 或手动触发），
  产物 artifact `yu-theme-debug`。
- 调试 APK 约 2.8MB（旧 Hchat 30MB）。

## 许可

沿用上游 MIT LICENSE（Copyright (c) 2026 Hchat contributors）。
