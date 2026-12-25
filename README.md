# Yu-Theme

微信界面主题美化（LSPosed / Xposed 模块）。**只做主题**，美化能力的实现思路借鉴两个上游：`zifeiyu9921/Hchat-alt-entry` 与 `Hchat-dev/Hchat-alt-entry`。

主题包驱动全部美化功能：气泡、聊天背景、输入栏 / 顶栏玻璃、快捷工具栏、底栏图标等。换风格只换主题包，不改代码。

## 主题包（`.hctheme.zip`）

```
visionglass.hctheme.zip
├── theme.json          # 格式、tokens / components / legacy / assets
└── assets/             # 图片资源（气泡、背景、底栏图标）
```

- `theme.json`：`format=HchatTheme`、`schemaVersion=1`。`tokens` 是设计令牌，`components` 按组件覆盖，
  `legacy` 直接写各美化功能的旧配置键（含 `enable` 开关），`assets` 声明资源键 → zip 内相对路径。
- `assets` 三类键：
  - `chatBackground`：聊天背景图
  - `bubbles`：14 个气泡槽位（`left_light` / `right_light` / `left_dark` / `right_dark` /
    `red_packet_*` / `transfer_*` / `system_light` / `system_dark`），PNG，支持九宫格（Android NPTC 或
    raw 1px 标记边）
  - `bottomBarIcons`：`wechat` / `contacts` / `discover` / `me`
- `legacy` 文本值写 `"@asset:<assetKey>"` 会把资源解压后的绝对路径喂给旧配置（底栏图标路径就是这样注入的）。
- 资源解压到 `Hchat/theme_assets/<id>/`；旧版 `.hctheme.json` 仍能导入。
- 导入入口：微信 → 设置 → Hchat → 实用功能 → 美化 → 主题 → 主题包。

## 内置主题：VisionGlass

取自 Figma 社区稿《WeChat UI - Apple Vision Pro》：灰调磨砂背景、白色半透明玻璃层、绿色气泡（`#19B94D`）。

- 源码与素材生成脚本：`design/visionglass/`（`theme.json` + `build_visionglass.py`）
- 产物：`app/src/main/assets/themes/visionglass.hctheme.zip`

改主题：

```bash
python design/visionglass/build_visionglass.py
```

## 代码地图

| 路径 | 作用 |
|---|---|
| `app/src/main/java/h/Hchat/ui/theme/` | 主题包解析、仓库（json / zip）、资产解压、prefs 覆盖层 |
| `app/src/main/java/h/Hchat/hooks/items/messagebubble/` | 气泡（含主题气泡图优先） |
| `app/src/main/java/h/Hchat/hooks/items/chatbackground/` | 主题聊天背景（新 hook） |
| `app/src/main/java/h/Hchat/hooks/items/custombottombar/` | 底栏图标 |
| `app/src/main/java/h/Hchat/hooks/items/floatingchatfooter/` 等 | 玻璃输入栏 / 顶栏 / 工具栏 / 卡片 |

## 构建

本机无 JDK / Android SDK，走 GitHub Actions：`.github/workflows/hctheme-build.yml`（push main 或手动触发），
产物为 debug 自签 APK，与官方版签名冲突，测试机需先卸载官方版。

## 来源与许可

- 复制自 [`zifeiyu9921/Hchat-alt-entry`](https://github.com/zifeiyu9921/Hchat-alt-entry) `alt-entry` 分支基线 `43901a4a657d`，保留原仓库源码、AAR、native 库与署名（MIT，Copyright (c) 2026 Hchat contributors）。
- 本仓库新增：主题包机制（`ui/theme/`）、主题设置页、聊天背景 hook、`design/visionglass/`、内置 VisionGlass 主题包、调试构建 workflow。
