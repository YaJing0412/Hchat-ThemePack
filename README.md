# Hchat-ThemePack（Hchat 主题包版）

> **来源**：本仓库基于 [`zifeiyu9921/Hchat-alt-entry`](https://github.com/zifeiyu9921/Hchat-alt-entry) 的 `alt-entry` 分支（基线 commit `43901a4a657d`）复制并定制，**新增主题包（hctheme）机制**。
> 主题包使用/实现说明见 [`docs/theme/hctheme-usage.md`](docs/theme/hctheme-usage.md)，设计文档见 [`docs/theme/hctheme-design.md`](docs/theme/hctheme-design.md)。

Hchat 是面向已解锁 Android 设备、LSPosed 和微信的功能扩展模块。本仓库是 `alt-entry` 频道的公开源码快照，并在其之上加入主题包（hctheme）机制：主题只是一份 `.hctheme.json` 参数文件，换风格不必改代码重新发版。

## 给新贡献者

不熟悉 Android、Hook 或 GitHub 也可以从这份教程开始：

**[AI Coding 完整教程：Termux + Codex + DexClub MCP + Hchat](docs/AI_CODING_TUTORIAL.md)**

贡献流程、PR 规范和安全要求已合并到 **[AI Coding 完整教程](docs/AI_CODING_TUTORIAL.md)**。

## 目录速览

```text
app/src/main/java/h/Hchat/
├── hooks/api/       可复用的微信 API
├── hooks/items/     各个独立功能
├── hooks/core/      功能注册、Hook 注册和调度
├── dexkit/          DexKit 定位与缓存
├── event/           模块内部事件
├── ui/              设置页面和 Miuix UI
└── utils/           反射、日志和通用工具

app/src/main/java/bsh/       BeanShell 脚本引擎
app/src/main/jniLibs/        ARM 32/64 位 native 库
app/libs/                    项目需要的本地 AAR
docs/                        功能、API、Agent 和开发文档
skills/                      Codex skill 源码
.github/workflows/           GitHub Actions 构建流程
server/plugin-market/        在线插件市场后端
```

## 快速开始

```sh
git clone --single-branch \
  https://github.com/YaJing0412/Hchat-ThemePack.git
cd Hchat-ThemePack
git status --short --branch
```

开始改代码前先阅读：

1. `AGENTS.md`
2. `docs/AI_CODING_TUTORIAL.md`
3. `docs/FEATURE_FRAMEWORK.md`
4. `docs/WECHAT_APIS.md` 或 `docs/SCRIPT_PLUGIN_API.md`

## 构建

仓库当前使用 Gradle Wrapper 9.5.1、Android Gradle Plugin 9.1.0、JDK 17 编译源码，GitHub Actions 使用 JDK 21；当前 `compileSdk` 和 `targetSdk` 是 37，`minSdk` 是 27。

正式 Release 默认开启 R8 和资源压缩。新贡献者没有项目签名证书时，应先做编译检查或使用自己的测试签名；更换证书生成的 APK 不能保证覆盖安装维护者发布的版本。

构建命令、无 R8 测试、签名和 GitHub Actions 说明全部写在 [AI Coding 完整教程](docs/AI_CODING_TUTORIAL.md) 中。

## 脚本插件

脚本插件运行在微信的 `Hchat/脚本插件/` 目录中。完整公开接口见：

- `docs/SCRIPT_PLUGIN_API.md`
- `app/src/main/assets/script_plugin_agent_guide.md`

脚本插件默认不要自动启用；需要 Hook 微信混淆类时，必须先获得当前版本的逆向证据。

## 安全提醒

本项目会加载 Xposed Hook、脚本和部分 native 代码。只安装可信 APK、脚本和 `.so`；不要把微信聊天数据库、账号凭据、服务器密码、签名证书或 API key 发给 AI、贴到 Issue 或提交到 Git。

## 来源与致谢

- 本仓库基于 [`zifeiyu9921/Hchat-alt-entry`](https://github.com/zifeiyu9921/Hchat-alt-entry) 的 `alt-entry` 分支（基线 commit `43901a4a657d327c0a49c8a1831ebde7088d023a`）复制并定制；初始提交完整保留了原仓库的源码、`app/libs` 本地 AAR、`jniLibs`、`docs/`、`skills/`、`server/`、`LICENSE` 与原有署名。
- 原项目作者与贡献者、许可证信息见原仓库与 `LICENSE`（MIT，Copyright (c) 2026 Hchat contributors）。
- 本仓库新增内容：`app/src/main/java/h/Hchat/ui/theme/`（主题包机制）、`.../ui/miuix/HchatThemePackPage.kt`（主题设置页）、`app/src/main/assets/themes/`（Cover-Light / Cover-Dark 内置主题）、`.github/workflows/hctheme-build.yml`（调试构建）、`docs/theme/`（设计、使用说明、示例与 Schema）。
