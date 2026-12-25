# Hchat「美化」主题包 Schema、适配层架构与微信版本升级适配流程

> 状态：技术设计稿（只读）。未修改 `zifeiyu9921/Hchat-alt-entry`（分支 `alt-entry`）的代码、未构建、未提交 PR。
> 目标仓库只读副本：工作区 `_tmp_analysis/Hchat-alt-entry-alt-entry`（与 v3 基线同一份快照：`UI/MiuixSettingsPage.kt` 754,522 B / `UI/MiuixSettingsPageSections.kt` 1,050,632 B / `UI/MiuixSettingsPagePages.kt` 419,624 B，字节数与 v3 记录一致；副本无 `.git`，v3 记录的 commit `43901a4a657d` 本次未能复核，标「待确认」）。
> 继承：`Hchat-美化功能界面样式与交互改造方案.md`（v3）与 `Hchat-美化设置页-界面草案预览.html`。术语沿用 v3 的 **A**（模块内「美化」设置界面）/ **B**（微信内美化效果）；视觉基准色沿用 v3 的 `Cover.png` 采样值。
> 配套样例（同目录）：`Hchat-主题包示例/Cover-Light.hctheme.json`、`Cover-Dark.hctheme.json`、`hctheme.schema.json`。
> 路径约定：`UI = app/src/main/java/h/Hchat/ui/miuix/`，`ITEMS = app/src/main/java/h/Hchat/hooks/items/`，`CORE = app/src/main/java/h/Hchat/hooks/core/`，`API = app/src/main/java/h/Hchat/hooks/api/runtime/`。
> 标记约定：**「待确认」= 本次没有从源码或素材直接读到证据的项**，不编造；表内的「现状」列均带文件:行号，可回到附录 A 核对。

---

## 目录

0. 结论摘要
1. 范围、术语与边界
2. 主题包 Schema 设计（含示例）
3. 适配层架构设计
4. 微信版本升级后的适配流程（SOP）
5. 实施路线与取舍
6. 待确认清单
附录 A 证据核对表（结论 → 文件:行）
附录 B `Cover-Light.hctheme.json` 全文
附录 C `Cover-Dark.hctheme.json` 全文
附录 D 交付文件与自检记录

---

## 0. 结论摘要

- **主题包 = 纯参数的数据文件**：JSON，扩展名 `.hctheme.json`，`schemaVersion: 1`；44 个 token 分「全局 token → 组件级覆盖 → 场景级覆盖」三层；支持单继承 `extends`（底包 + 子主题 + 按部位覆盖）与可选 `variants`（light/dark）；解析顺序固定，缺省回落到父包或代码内置默认。
- **适配层 5 层**：主题包仓库（Repository）→ 解析/校验（Parser + Validator）→ Token 解析与继承合并（Resolver）→ ThemeProvider / CompositionLocal 注入（`HchatThemeStore` + `LocalHchatTheme`）→ 组件/槽位渲染与原界面接管层（执行器）。A 端（设置页，Compose）读 `LocalHchatTheme`；B 端（微信原生 View / Drawable）读进程级 `HchatThemeStore`，并复用现有 `updateConfig(...)` 热更新通道；两边都**不重启微信**即可生效。
- **老用户设置不丢**：老 prefs 一个键都不删；新增 `Hchat_theme_config` 存主题 id 与 override 记录；迁移器按「原值 ≠ 旧默认」判定「已自定义」并写入 override，其余记为「跟随主题」——升级后观感与升级前一致。
- **微信升级 SOP 7 步**：取安装包 → 自动扫描 → 读命中报告 → 只补未命中 → 旧版+新版最小回归 → 更新「已验证版本」表 → 发布。适配规则按「`versionCode` + 版本指纹」组织，每个 AnchorSlot 挂多条候选规则；单槽位失效只回退该槽位、连续异常进安全模式、未验证版本默认不接管 B 端。
- **路线 4 期**（§5.1）：P1 骨架（token 注册表 + Schema + 默认值）→ P2 加载与注入（仓库 / Store / 主题设置页 / 公共控件）→ P3 内置主题 + B 端接入 + 版本适配模型 → P4 外部主题包导入与可视化编辑。总量约 **33–40 人日（±30%）**。

| 问题 | 本稿的回答 | 章节 |
|---|---|---|
| 换风格还要发版吗？ | 不用。新增或修改一个 `.hctheme.json` 即可；只有「新增 token」才需要改代码发版 | §2.3、§2.9 |
| 主题包能改什么？ | 颜色 / 圆角 / 玻璃强度 / 描边 / 字号 / 间距 共 44 个 token；不能写类名、资源 id、Hook、脚本 | §2.9、§5.2 |
| 主题怎么立刻生效？ | `HchatThemeStore` 监听 prefs → `StateFlow<ResolvedTheme>` → `LocalHchatTheme` 触发重组；B 端走现有 `updateConfig()` | §3.5 |
| 老用户已保存的值怎么办？ | 老键全保留；迁移器把「改过的值」记成 override，未改过的「跟随主题」 | §3.7 |
| 微信升级怎么办？ | 7 步 SOP + 命中报告 + 按槽位的最小回归清单 + 版本支持表 | §4 |
| 低端机怎么办？ | 三档设备策略钳制模糊/折射/色散，不放大默认值；API < 33 沿用半透明 fallback | §5.3 |

### 0.1 相对 v3 的变化

| 项 | v3 | 本稿 |
|---|---|---|
| 主题来源 | 代码内两个 Kotlin 文件 `HchatTokens.kt`、`HchatGlassSpec.kt`（v3 §5.2） | 外置为 `.hctheme.json` 主题包；代码内只保留 `HchatTokenRegistry`（名称/类型/范围/默认值的唯一真源），主题包只能给注册表里的 token 赋值 |
| 颜色 token | 浅/深两套写死在代码 | 由主题包 `tokens` 决定；代码只保留内置默认值（= §2.3 的默认列） |
| 保存模型 | 「统一即时生效 + 可重置」（v3 §5.1 #1） | 即时生效不变；新增「跟随主题 / 已自定义」两种取值来源（§3.7） |
| 玻璃参数 | `HchatGlassSpec` 共享常量（v3 §5.2） | 并入 token（`blurLevel` / `glassAlpha` / `refractionLevel` / `dispersion` / `glassStrokeWidth` / `glassHighlight` / `glassShadow`），每个组件在 `components` 中覆盖自身默认值 |
| 微信版本适配 | v3 §7 仅列为风险 | 独立第 4 章：版本适配模型、7 步 SOP、命中报告、最小回归清单、失效隔离与安全模式、版本支持表模板 |
| 行号校正 | v3 记 `MessageBubbleFeature.kt:63` 为 `MessageBubbleRenderer` | 类定义实际在 `:68`（`:63` 是它的 `companion object`），本稿按实读行号引用 |

---

## 1. 范围、术语与边界

### 1.1 范围（沿用 v3 的 A / B 划分）

| 范围 | 包含 | 本稿的落点 |
|---|---|---|
| **A · 模块内「美化」设置界面** | 「美化」分组页 15 项（`UI/MiuixSettingsPage.kt:3208`）、各页二级页、公共控件（`SettingsCard` / `SwitchRow` / `InputRow` / `ColorPickerRow` / `BottomActionBar` / `InsetDivider` ）、`HchatMiuixTheme`（`:2899`） | 主题包的 A 端消费方；公共控件改为读 token（§3.3） |
| **B · 微信内美化效果** | 消息气泡、悬浮聊天底栏 / 顶栏、快捷工具栏、主界面列表栏、主界面右上角菜单、长按菜单、自定义/悬浮底栏、首页文字颜色、会话时间样式、输入框提示、头像类 | 主题包的 B 端消费方（`widget.*` 组件）+ 版本适配槽位表（§4.1） |
| 不在范围 | 与美化无关的微信功能、脚本插件市场、Agent 页面 | 不涉及 |

### 1.2 术语表（两套「槽位」不要混）

| 术语 | 代码名 | 定义 |
|---|---|---|
| **主题包** | `HchatThemePack` | 一份 `.hctheme.json`。一个 `id` + 一个 `appearance`（`light`/`dark`/`both`） |
| **Token** | `HchatToken` | 可被主题赋值的设计变量。名称、类型、取值范围、默认值由代码内 `HchatTokenRegistry` 定义（§2.3） |
| **主题槽位** | `ThemeSlot` | 组件上某个可被主题决定的取值点，实现上就是「组件 id + token 名」，例：`("settings.card", "radiusCard")` |
| **组件 id** | `componentId` | 主题可覆盖的作用域，固定 18 个（§2.3.2），例：`settings.card`、`widget.messageBubble` |
| **场景 id** | `sceneId` | 界面场景，固定 5 个：`settings` / `home` / `chat` / `profile` / `popup`（§2.3.2） |
| **适配槽位** | `AnchorSlot` | 微信内一处被接管的界面位置，例：`chat.bubble`、`home.bottomBar`（**与主题槽位无关**，见 §4.1） |
| **锚点** | `Anchor` | 在宿主里定位类 / 方法 / 资源 / 视图结构的条件（类名后缀、资源名、字符串、方法签名、层级形状） |
| **候选规则** | `CandidateRule` | 挂在某个 AnchorSlot 上、带版本条件的一条「锚点 + 动作」规则 |
| **版本指纹** | `fp` | 由 `versionName`/`versionCode`/`clientVersion`/`tinkerId`/`patchId` 计算出的 12 位十六进制摘要（§4.1） |
| **命中报告** | `HitReport` | 一次扫描的产物：每个 AnchorSlot 命中 / 未命中 / 命中了哪条候选规则 |
| **兼容映射** | `HchatLegacyTokenMap` | 老 prefs 键 → token 的对照表（§3.7） |

### 1.3 主题包能 / 不能（结论先行，细则见 §2.9、§5.2）

- **能**：颜色、圆角、玻璃强度（模糊 / 不透明度 / 折射 / 色散 / 描边 / 高光 / 阴影）、描边、字号、间距。
- **不能**：布局结构、Hook 定位、类名 / 资源 id、功能开关（enable）、动画曲线、手势、模糊算法、任何可执行内容。
- **一句话原则**：**主题包只存参数、不存标识符**。新增一个可调参数 = 改代码发一次版；已有参数换值 = 只改文件。

---

## 2. 主题包 Schema 设计

### 2.1 为什么选 JSON（JSON vs YAML vs TOML）

| 维度 | **JSON（采用）** | YAML | TOML |
|---|---|---|---|
| Android 端解析依赖 | 仓库已在用 `org.json`（`ITEMS/quicktoolbar/QuickToolbarSettings.kt` 的 `JSONArray/JSONObject`；`UI/MiuixSettingsPage.kt:2649` `HchatConfigBackup` 也用 `JSONObject`）→ **0 新增依赖** | 需引入 YAML 解析库（新增 AAR/依赖与体积） | 需引入 TOML 解析库 |
| 体积/混淆 | 小 | 中 | 小 |
| 手写容错 | 括号严格、位置可定位（`JSONException` 带 offset） | 缩进陷阱、隐式类型（`no`→false、`1.0`→float） | 好 |
| 注释 | 不支持（用 `description` 字段承担） | 支持 | 支持 |
| Schema 生态 | JSON Schema 2020-12 成熟，VS Code / CI 直接校验 | 有，但不如 JSON Schema 普及 | 弱 |
| 与既有「配置备份」一致 | `HchatConfigBackup` 就是 JSON（`format/version/prefs`） | 不一致 | 不一致 |
| 多行字符串/参考图备注 | 用字段数组 `reference.screens` | 更顺手 | 一般 |

**结论**：JSON。YAML/TOML 的人机友好优势在「主题包很小（样例 44 token、约 6 KB）」的前提下收益有限，而引入第二个解析库的维护成本（混淆规则、依赖体积）更高。若未来作者群体变大，可以在 P4 的可视化编辑器里「导出 YAML 再转 JSON」，不改变加载链路。

### 2.2 文件形态与顶层结构

- 扩展名 `.hctheme.json`，UTF-8（无 BOM），单文件 ≤ 256 KB；一份文件 = 一个主题包 = 一个 `appearance`。
- `id` 规则：`^[a-z0-9]+(\.[a-z0-9][a-z0-9-]*)*$`（例：`cover.light`、`cover.light.compact`）；同一 `id` 的更新以 `version`（语义化 `MAJOR.MINOR.PATCH`）比较。
- 建议文件名 `<id>.hctheme.json`（不强制，加载按 `id` 去重）。

**顶层字段表**

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `format` | string | 是 | 固定 `"HchatTheme"`；用来在导入时快速识别「这是不是主题包」 |
| `schemaVersion` | int | 是 | 当前只接受 `1`。大于模块支持版本 → 拒装并提示升级模块 |
| `id` | string | 是 | 主题包唯一标识（规则见上） |
| `name` | string | 是 | 展示名（≤48 字） |
| `version` | string | 是 | 主题包版本，`x.y.z` |
| `appearance` | `light` / `dark` / `both` | 是 | `both` 时必须同时给 `variants.light` 与 `variants.dark` |
| `extends` | string | 否 | 父主题包 `id`（单继承，§2.5）。省略 = 直接基于代码内置默认 |
| `author` | string | 否 | 作者 |
| `description` | string | 否 | 说明（≤280 字） |
| `tags` | string[] | 否 | 标签（≤10 个） |
| `reference` | object | 否 | 参考图元数据：`image` / `source` / `screens` / `sampledAt`；**只是元数据，不参与渲染** |
| `pendingCalibration` | string[] | 否 | 作者标记「待校准」的 token 名；校验时提示，UI 可显示「待校准」角标 |
| `requires` | object | 否 | `{ "moduleVersionCode": n }`：低于该模块版本机子不加载（向前兼容用） |
| `tokens` | map | 是 | 全局 token（L1），§2.3 |
| `components` | map<componentId, map<token,value>> | 否 | 组件级覆盖（L2），§2.4 |
| `scenes` | map<sceneId, {tokens?, components?}> | 否 | 场景级覆盖（L3），§2.4 |
| `variants` | `{light?, dark?}` | 否 | 可选外观变体，§2.6；变体块内只允许 `tokens` |

**最小骨架（合法即可加载）**

```json
{
  "format": "HchatTheme",
  "schemaVersion": 1,
  "id": "example.minimal",
  "name": "Minimal",
  "version": "1.0.0",
  "appearance": "light",
  "tokens": {
    "accent": "#5E80F1",
    "radiusCard": 24
  }
}
```

> 只写 2 个 token 也是合法主题包：其余 42 个自动回落到父包 / 内置默认（§2.7）。

### 2.3 Token 命名体系

#### 2.3.1 命名与取值约定

- **字符串（颜色）**：`#RRGGBB` 或 `#AARRGGBB`（`#AARRGGBB` 为 Android 习惯：alpha 在前）。主题包里**不允许** `rgb()`、命名色、渐变字符串。
- **数值**：长度单位一律 dp（小数允许，如 `0.7`）；字号单位 sp；百分比用 0–100 的整数（`glassAlpha: 24` 表示 24%）；`refractionLevel` 与现有 `refraction` 同量纲 0–36。
- **布尔**：`dispersion`。
- **命名**：camelCase。前缀即语义族：`radius*` / `bubble*` / `glass*` / `text*` / `surface*` / `fontSize*` / `space*` / `divider*` / `stroke*`。
- 每个 token 的**类型与范围**由 `HchatTokenRegistry` 写死；越界值由校验器**钳制并告警**（不拒装）；类型错误是 fatal（拒装）。

#### 2.3.2 作用域：组件 id 与场景 id（固定枚举，未知 id 告警并忽略）

**组件 id（18 个）**

| 分组 | componentId | 对应界面 / 现有实现 |
|---|---|---|
| A 设置页 | `settings.card` | `SettingsCard`（`UI/MiuixSettingsPagePages.kt:5279`，现 18.dp 硬编码） |
| A | `settings.switchRow` | `SwitchRow` 两个重载（`:5292` / `:5324`） |
| A | `settings.inputRow` | `InputRow`（`:5408`，现 `RoundedCornerShape(10.dp)`） |
| A | `settings.colorPicker` | `ColorPickerRow`（`:5462`） |
| A | `settings.bottomAction` | `BottomActionBar`（`:7408`；全仓 182 处，其中 85 处是纯「返回」） |
| A | `settings.groupRow` | `FeatureListCard` / `FeatureGroupRow`（`UI/MiuixSettingsPageSections.kt:10035` / `:10058`） |
| A | `settings.slider` | 4 套玻璃滑杆 + 2 处手写（见 §3.3） |
| B | `widget.messageBubble` | `MessageBubbleRenderer`（`ITEMS/messagebubble/MessageBubbleFeature.kt:68`）+ `LiquidGlassCardDrawable`（`UI/liquid/LiquidGlassCardDrawable.kt:57`） |
| B | `widget.homeListCard` | `HomeListCardRuntime`（`ITEMS/homelistcard/HomeListCardFeature.kt:85`）/ `LauncherListCardController`（`:477`） |
| B | `widget.homeListCard.profile` | 个人资料 / 我的资料卡（`HomeListCardSettings` 的 `profile*` / `contactProfile*` 组） |
| B | `widget.floatingFooter` | `FloatingChatFooterController`（`ITEMS/floatingchatfooter/FloatingChatFooterController.kt:125`） |
| B | `widget.floatingTopBar` | `FloatingChatTopBarController`（`ITEMS/floatingchattopbar/FloatingChatTopBarController.kt:105`） |
| B | `widget.quickToolbar` | `QuickToolbarOverlay`（`ITEMS/quicktoolbar/QuickToolbarOverlay.kt:92`） |
| B | `widget.homeTopMenu` | `HomeTopMenuRuntime`（`ITEMS/hometopmenu/HomeTopMenuFeature.kt:51`） |
| B | `widget.contextMenu` | 长按菜单玻璃 `FloatingContextMenuController`（`:114`）/ `PopupMenuGlassSession`（`:464`） |
| B | `widget.floatingBottomBar` | `UI/FloatingBottomBar.kt` + `FloatingBottomBarSettings`（`ITEMS/custombottombar/CustomBottomBarSettings.kt:3`） |
| B | `widget.customBottomBar` | `CustomBottomBarContent.kt` + `CustomBottomBarRuntime`（`ITEMS/custombottombar/CustomBottomBarFeature.kt:132`） |
| B | `widget.avatar.round` | `RoundAvatarRuntime`（`ITEMS/roundavatar/RoundAvatarFeature.kt:63`） |

**场景 id（5 个）**

| sceneId | 覆盖含义 |
|---|---|
| `settings` | A 端设置页（含主题页、美化分组页、各功能页） |
| `home` | 微信主界面（列表栏、右上角菜单、底栏、首页文字） |
| `chat` | 会话页（气泡、顶栏、底栏/输入栏、快捷工具栏、长按菜单、时间） |
| `profile` | 个人资料 / 联系人资料 / 我的资料 |
| `popup` | 弹层 / 菜单 / 选择器（含 `PopupChoiceRow`、`WindowDropdownMenu`、长按菜单） |

#### 2.3.3 全量 token 注册表（44 个，`schemaVersion: 1`）

> 「默认（浅）/ 默认（深）」两列即代码内 `HchatTokenRegistry` 的初值（= 内置默认色板，取自 v3 视觉基准），也是任何主题包缺省时的回落值。
> 「现状对应」列：能对上现有代码常量/键的写明来源；写「新增」的是本稿提出、现状代码里还没有对应物（默认取 0 或 100 以保证「不改变现状」）。

> 与需求举例的对照：`accent` / `onAccent` / `bubbleIn` / `bubbleOut` / `radiusBubble` / `radiusCard` / `blurLevel` / `strokeWidth` 与举例同名，直接采用；举例里的 `surface` / `surfaceCard` 在本表拆成 `surface`（卡片/容器）与 `surfaceAlt`（列表行/次级容器），另有 `surfaceRaised`（选中/上浮）与 `surfaceSunken`（搜索框/输入槽）表达层次。

**颜色（20）**

| token | 类型 | 浅色默认 | 深色默认 | 消费方 | 现状对应 / 来源 |
|---|---|---|---|---|---|
| `page` | color | `#FAFAFA` | `#232323` | A 页底 / B 场景背景 | v3 采样（浅 ① / 深 ③ 卡片间隙） |
| `surface` | color | `#FFFFFF` | `#373737` | 卡片 / 容器 | v3 采样（深 ③ `#373737`） |
| `surfaceAlt` | color | `#F5F5F5` | `#2E2E2E` | 列表行 / 次级容器 | 浅：Cover ① Cloud 行 `#F5F5F5`；深：派生（待校准） |
| `surfaceRaised` | color | `#FFFFFF` | `#4B4B4B` | 选中胶囊 / 上浮块 | 深：Cover ③ 选中胶囊 `#4B4B4B` |
| `surfaceSunken` | color | `#EFEFEF` | `#2A2A2A` | 搜索框 / 输入槽 | 浅：Cover ① 搜索框 `#EFEFEF`；深：派生 |
| `textPrimary` | color | `#14171F` | `#FFFFFF` | 标题 / 正文 | v3 采样 |
| `textSecondary` | color | `#7B7B7B` | `#A0A0A0` | 副标题 / 预览 | v3 采样 |
| `textTertiary` | color | `#B2B2B2` | `#7C7C7C` | 时间戳 / 辅助 | 浅：v3；深：派生 |
| `accent` | color | `#5E80F1` | `#90A8F8` | 主强调 | v3 基准（浅 ① `+ New` / 深 ③ FAB） |
| `onAccent` | color | `#FFFFFF` | `#14171F` | 强调上的文字 / 图标 | 浅：白色文字；深：FAB 图标采样 ≈`#172233`，取墨色 `#14171F` |
| `accentSoft` | color | `#E8EBFD` | `#2A3550` | 强调浅底 | 浅：html `--accent-soft`；深：派生 |
| `bubbleIn` | color | `#EBEBEB` | `#373737` | 收到气泡底 | 浅：Cover ② 左气泡；深：取深色卡片色（待校准） |
| `bubbleOut` | color | `#CFD8F2` | `#444B63` | 发出气泡底 | 浅：Cover ② 右气泡；深：派生 = `accent` 30% 混 `page`（待校准） |
| `bubbleInText` | color | `#14171F` | `#FFFFFF` | 收到气泡文字 | 对应 `MessageTextColorSettings`（`ITEMS/messagetextcolor/MessageTextColorSettings.kt` 4 个颜色键，`DEFAULT_ENABLE = false`）；是否映射见 §6-4 |
| `bubbleOutText` | color | `#14171F` | `#FFFFFF` | 发出气泡文字 | 同上 |
| `divider` | color | `#ECEEF3` | `#3A3A3A` | 分割线 / 描边 | 浅：html `--line`；深：派生 |
| `danger` | color | `#D93025` | `#FF6B5E` | 警示（重置 / 危险操作） | 现状散落硬编码 `0xFFD93025`：grep 复核 `Pages.kt` 5 处、`Sections.kt` 10 处、`MiuixSettingsPage.kt` 1 处（v3 记为 7 / 19，口径不同） |
| `success` | color | `#2FB36D` | `#4CC38A` | 成功 / 已保存 | 浅：html `--ok`；深：派生 |
| `glassTint` | color | `#FFFFFF` | `#2C2C2E` | 玻璃填充基色 | `LiquidGlassCardDrawable` 现按 `isDark` 写死 (255,255,255) / (44,44,46)（`:409` / `:411`） |
| `glassRim` | color | `#FFFFFF` | `#FFFFFF` | 玻璃边缘高光色 | 现 `rimColors` 写死 255,255,255（`:462` 起） |

**圆角（7）**

| token | 类型 / 范围 | 浅 | 深 | 消费方 | 现状对应 |
|---|---|---|---|---|---|
| `radiusBubble` | int 6–32 | 24 | 24 | `widget.messageBubble` | `MessageBubbleSettings.DEFAULT_LIQUID_CORNER_RADIUS = 24` |
| `bubbleTailRadius` | int 0–16 | 0 | 0 | `widget.messageBubble` 方向尾角 | **新增能力**（现状四角同圆角，`LiquidGlassCardStyle` 只有 `cornerRadiusDp`）；0 = 与现状等价 |
| `radiusCard` | int 8–36 | 18 | 18 | `settings.card`、`widget.homeListCard`、`widget.homeListCard.profile` | 现状 `SettingsCard` 18.dp 硬编码；列表卡 `HomeListCardSettings.DEFAULT_CORNER_RADIUS = 48`、资料卡 24 |
| `radiusControl` | int 8–32 | 24 | 24 | `widget.floatingFooter` / `floatingTopBar` / `quickToolbar` / `homeTopMenu` / `contextMenu` | 各 `*Settings.DEFAULT_CORNER_RADIUS = 24` |
| `radiusInput` | int 6–24 | 10 | 10 | `settings.inputRow` | `InputRow` `RoundedCornerShape(10.dp)`（`Pages.kt:5408`） |
| `radiusMenu` | int 8–32 | 24 | 24 | `widget.contextMenu` / `popup` 场景 | 菜单默认 24 |
| `radiusPill` | int，仅 `999` | 999 | 999 | 全圆角胶囊 / 标签 / 主按钮（`settings.bottomAction`） | 特殊值：`999` = 取高度一半；其它值一律钳到 999 |

**玻璃（7）**

| token | 类型 / 范围 | 浅 | 深 | 说明 | 现状对应 |
|---|---|---|---|---|---|
| `blurLevel` | int 0–40（dp） | 6 | 6 | 模糊半径 | 各 Settings `DEFAULT_BLUR_RADIUS = 6` |
| `glassAlpha` | int 0–100（%） | 24 | 24 | 玻璃表面不透明度 | 各 Settings `DEFAULT_GLASS_ALPHA = 24`；`LiquidGlassCardDrawable` 的 `bgAlpha` |
| `refractionLevel` | int 0–36 | 14 | 14 | 边缘折射（dp） | 各组件不同：气泡 0 / 顶栏 14 / 底栏 30 / 工具条 12 / 列表 0 / 菜单 14 → 由 `components` 逐组件覆盖（§2.8） |
| `dispersion` | bool | false | false | 色散 | 各 Settings `DEFAULT_DISPERSION = false` |
| `glassStrokeWidth` | number 0–4（dp） | 0.7 | 0.7 | 玻璃 rim 描边宽度 | `rimPaint.strokeWidth = (0.7f * density).coerceAtLeast(1f)`（`LiquidGlassCardDrawable.kt:97`） |
| `glassHighlight` | int 0–150（%） | 100 | 100 | 高光（rim / bloom / innerHalo 的 alpha 总系数） | **新增**；100 = 现状 |
| `glassShadow` | int 0–150（%） | 100 | 100 | 外阴影 / 投影强度 | **新增**；100 = 现状（`peakAlpha = if (isDark) 0.24f else 0.082f`，`:355`） |

**描边（2）**

| token | 类型 / 范围 | 浅 | 深 | 说明 |
|---|---|---|---|---|
| `strokeWidth` | number 0–4（dp） | 0 | 0 | 普通描边宽度（卡片 / 输入框 / 按钮）；0 = 无 |
| `strokeColor` | color | `#ECEEF3` | `#3A3A3A` | 描边颜色 |

**字号（3）**

| token | 类型 / 范围 | 浅 / 深 | 说明 | 现状对应 |
|---|---|---|---|---|
| `fontSizeRowTitle` | int 13–18（sp） | 15 | 行标题 | v3 §4A「标题 15sp Medium」 |
| `fontSizeRowSubtitle` | int 10–15（sp） | 12 | 副标题 | 现状 `SwitchRow` 副标题 12.sp 硬编码 |
| `fontSizeCaption` | int 9–13（sp） | 11 | 辅助 / 时间 / 标签 | v3 §4A「辅助 11sp」 |

**间距（5）**

| token | 类型 / 范围 | 浅 / 深 | 说明 | 现状对应 |
|---|---|---|---|---|
| `spacePagePaddingH` | int 8–24（dp） | 16 | 页面左右边距 | html `--pad-x:16` |
| `spaceCardPaddingH` | int 8–20（dp） | 12 | 卡片横向内边距 | `SettingsCard` `padding(horizontal = 12.dp)` |
| `spaceRowPaddingV` | int 8–18（dp） | 14 | 行纵向内边距 | `SwitchRow` `padding(16.dp, 14.dp)` |
| `spaceCardGap` | int 6–20（dp） | 12 | 卡片间距 | 新增（**待确认** 现状值，暂取 12） |
| `dividerInset` | int 0–24（dp） | 16 | 分割线左缩进 | `InsetDivider(start = 16.dp)`（`Pages.kt:7917`） |

> 玻璃相关 token 的物理含义与现有实现对齐：`LiquidGlassCardStyle`（`LiquidGlassCardDrawable.kt:33`）的字段是 `cornerRadiusDp / blurRadiusDp / bgAlpha / refractionDp / dispersion / isDark`，`ChatLiquidGlassParams`（`ChatLiquidGlassSurface.kt:95`）是 `blurRadiusDp / refractionDp / dispersion` —— 所以主题 token 可以直接落到这两个参数类，不需要改绘制算法。

### 2.4 三层覆盖与解析顺序

| 层 | JSON 位置 | 作用域 | 典型用途 |
|---|---|---|---|
| L1 全局 token | `.tokens.<token>` | 整个主题包 | 品牌色、全局圆角、默认玻璃强度 |
| L2 组件级覆盖 | `.components.<componentId>.<token>` | 一个组件（跨场景） | 气泡 20dp 但卡片 24dp；底栏折射 30 但顶栏 14 |
| L3 场景级覆盖 | `.scenes.<sceneId>.tokens.<token>` 或 `.scenes.<sceneId>.components.<componentId>.<token>` | 一个场景（可再限定组件） | 「会话场景里气泡用 #EBEBEB / #CFD8F2」「设置页边距 16」 |

**解析顺序（同一 token 有多处赋值时，自上而下第一个命中即生效）**

```text
for layer in [当前主题包, 父主题包, 祖父主题包 …, 内置默认]:
    1. scenes.<scene>.components.<component>.<token>     // 场景 + 组件（最具体）
    2. scenes.<scene>.tokens.<token>                      // 场景
    3. components.<component>.<token>                     // 组件
    4. variants.<appearance>.tokens.<token>               // 外观变体（仅 both 包）
    5. tokens.<token>                                     // 全局
→ 都没命中：使用 HchatTokenRegistry 的默认值（按 appearance 选浅/深列），并记一条 info
```

**要点**

- **「子主题 > 父主题」优先于「同级更具体」**：只要当前包在某一层写了值，就不会回落到父包的同层或更具体层。这样「子主题改全局色就真的改掉」。（与 CSS 的 specificity 语义相反，作者直觉上更好解释。）
- **同一包内**：场景 + 组件 > 场景 > 组件 > 变体 > 全局（越具体越优先）。
- 合并规则：对象逐键合并、标量直接替换、数组整体替换（当前只有 `tags` / `pendingCalibration` / `reference.screens` 等元数据数组，不参与解析）。
- 解析结果是一份**不可变**的 `ResolvedTheme`（解析后做快照缓存，见 §3.5）。

**解析示例（取 `Cover-Light` + 场景 `chat` + 组件 `widget.messageBubble`）**

| 查询 | 命中位置 | 结果 |
|---|---|---|
| `radiusBubble` | 场景层 `scenes.chat.components.widget.messageBubble` | 20 |
| `bubbleIn` | 场景层 `scenes.chat.tokens` | `#EBEBEB` |
| `glassAlpha` | 组件层 `components.widget.messageBubble` | 24 |
| `blurLevel` | 组件层 | 6 |
| `refractionLevel` | 组件层 | 0 |
| `spaceCardPaddingH` | 全局 `tokens` | 12 |
| `radiusMenu`（`widget.messageBubble`，场景 `chat`） | 无命中 → 内置默认 | 24 |
| `radiusCard`（`settings.card`，场景 `settings`） | 组件层 `components.settings.card` | 24 |

### 2.5 继承与混搭（`extends`）

- **单继承**：`extends` 只能写一个父包 `id`；解析器按「当前 → 父 → 祖父」逐层查找（§2.4），**最大深度 4**，出现环直接 fatal。
- 父包找不到（没装/被删）→ **整包拒绝加载**并提示「缺少父主题包 `xxx`」，不静默回落（避免作者以为生效了其实没生效）。
- 外观一致性：父包 `appearance` 必须是 `both` 或与子包相同；否则告警（仍可加载，按子包外观解析）。
- 「底包 + 子主题 + 按部位覆盖」= `extends` + `components`/`scenes`；**混搭** = 派生一个只写 `components` 的薄子主题（文件可小到几百字节）。

**子主题示例（完整可校验，已通过本稿校验器）**

```json
{
  "format": "HchatTheme",
  "schemaVersion": 1,
  "id": "cover.light.compact",
  "name": "Cover Light · Compact",
  "version": "1.0.1",
  "appearance": "light",
  "extends": "cover.light",
  "author": "Hchat 美化（示例）",
  "description": "子主题：继承 Cover Light，只把设置页卡片圆角收小、把快捷工具栏压薄。",
  "tokens": { "radiusCard": 18 },
  "components": {
    "settings.card": { "radiusCard": 18 },
    "widget.quickToolbar": { "radiusControl": 18 }
  },
  "scenes": { "popup": { "tokens": { "radiusMenu": 18 } } }
}
```

解析：`radiusBubble` 等未写的 token 全部来自父包 `cover.light`；`settings.card` 的 `radiusCard` 在自己这一层命中 18，**不会**再回落到父包的 24；`scenes.popup.radiusMenu` 只影响 `popup` 场景。

### 2.6 可选变体（`variants`）

- 当 `appearance = "both"` 时，`variants.light` / `variants.dark` 必须都存在（可只写差异 token）；变体块**只允许 `tokens`**（不写 `components`/`scenes`，避免「变体里再套组件」的两义性）。
- 运行时：`HchatThemeStore` 按系统 `uiMode`（现有 `isDarkMode()`，`UI/MiuixSettingsPagePages.kt:9592`）选 `light` / `dark` 变体；找不到对应变体 → fatal。
- 如果用户给浅色/深色分别选了**单外观包**（`cover.light` / `cover.dark`，见 §2.8），则不看 `variants`：`theme.pack.light` 与 `theme.pack.dark` 各自解析（本稿默认推荐做法，配置更直观）。

**双外观包示例（完整可校验）**

```json
{
  "format": "HchatTheme",
  "schemaVersion": 1,
  "id": "hchat.neutral",
  "name": "Hchat Neutral",
  "version": "1.0.0",
  "appearance": "both",
  "tokens": { "radiusBubble": 24, "radiusCard": 18, "blurLevel": 6, "glassAlpha": 24, "refractionLevel": 14 },
  "variants": {
    "light": { "tokens": { "page": "#FAFAFA", "surface": "#FFFFFF", "accent": "#5E80F1" } },
    "dark":  { "tokens": { "page": "#232323", "surface": "#373737", "accent": "#90A8F8" } }
  }
}
```

### 2.7 校验规则与默认值回落

**三级结果**（`HchatThemeValidator.validate(pack) → ThemeReport`）

| 级别 | 含义 | 处理 |
|---|---|---|
| **fatal** | 装不了 | 拒装，保留当前主题；报告给用户（导入页 / 日志） |
| **warn** | 能装，但有问题 | 写入报告；按规则修正（钳制 / 忽略 / 回落） |
| **info** | 提示 | 仅日志 |

**fatal（结构 + 语义硬错误）**

1. 不是合法 JSON / 顶层不是对象 / 超过 256 KB / 超过 8 层嵌套。
2. `format != "HchatTheme"`、缺 `id/name/version/appearance/tokens`、`id` 不符合命名规则、`version` 不是 `x.y.z`。
3. `schemaVersion` 不是 1（**高于**模块支持 → 提示升级模块；**低于** → 走旧解析器，当前只有 1）。
4. token 类型错误：颜色 token 不是合法 `#RRGGBB` / `#AARRGGBB`；数值 token 给了字符串或布尔；`dispersion` 给了数字。
5. `extends` 不存在、成环、链深 > 4；`appearance = both` 但没有 `variants.light`/`variants.dark`。
6. 未知 `componentId` / `sceneId`（拼写错误必须显式暴露，不静默忽略）。

**warn（能装，需要修正/提示）**

1. **未知 token**：`tokens` / `components` / `scenes` 里出现注册表没有的名字 → 忽略该键 + 报告（向前兼容：新版本模块新增的 token 在旧模块上只告警）。
2. **越界**：数值超出注册表范围 → 钳制到边界（如 48 → 32）并告警。
3. **对比度提示**（只提示不阻断）：`textPrimary` 对 `page`/`surface` < 7.0；`textSecondary` 对 `page` < 4.0；`textTertiary` 对 `page` < 1.8；`onAccent` 对 `accent` < 3.0；`bubbleInText`/`bubbleOutText` 对各自气泡 < 4.5；`textPrimary` 对 `surfaceRaised` < 4.5。
4. **高开销提醒**：`blurLevel > 12`、`refractionLevel > 20`、`dispersion = true`、`glassAlpha < 20`、`glassHighlight > 110` → 提示「低端机上会被降级（§5.3）」。
5. `pendingCalibration` 里的名字不在注册表 → 提示。
6. 子包与父包 `appearance` 不一致；`variant` 里出现非 `tokens` 字段（这些会被 schema 拒绝，若运行时宽容解析则告警）。

**默认值回落（逐条说清）**

| 情形 | 回落结果 |
|---|---|
| token 在包、父包、内置默认都没写 | `HchatTokenRegistry.default(appearance, token)`（§2.3.3 表格默认列） |
| token 值越界 | 钳制到范围内（不是回落到默认） |
| token 类型非法 | **整包 fatal 拒装**，不做单项回落（避免作者以为改了、实际静默回到默认） |
| 未知 token | 忽略该键 |
| 父包缺失 / 环 | 整包 fatal |
| 导入的包 `requires.moduleVersionCode` > 当前模块版本 | 拒绝加载并提示「需要模块版本 ≥ n」 |
| `appearance=dark` 的包被用在浅色模式 | 允许使用（用户显式选择），UI 显示「深色主题（当前为浅色模式）」角标 |
| 新模块读取旧包（缺新 token） | 新 token 取内置默认，info 记录 |

> 类型非法这里取「整包拒装」而不是「单项回落」：主题包是作者手工维护的，**静默回落到默认**会让作者以为改了；整包拒装 + 报告更早暴露问题。运行时加载器（`HchatThemeParser`）在调试构建里输出完整报告；发布构建只记 `HLog.w` 摘要。

**校验报告示例（`ThemeReport`；这里示意「第三方包把 radiusBubble 写成 48」的返回，导入页/适配体检页直接展示）**

```json
{
  "ok": true,
  "packId": "example.thirdparty",
  "version": "0.2.0",
  "schemaVersion": 1,
  "appearance": "light",
  "fatal": [],
  "warn": [
    { "code": "W_CLAMP", "token": "radiusBubble", "message": "48 超出 [6,32]，已钳制为 32" }
  ],
  "info": [
    { "code": "I_DEFAULTED", "token": "bubbleTailRadius", "message": "未赋值，使用内置默认 0" }
  ],
  "resolvedTokens": 44,
  "calibrationPending": []
}
```

### 2.8 示例：由 `Cover.png` 采样生成的 Light / Dark 主题

**采样方法**：对 `Cover.png`（2048×1152，`_tmp_analysis/Cover.png`，1,554,263 B）的平坦区域取中位数（±2–4 抖动）；圆角按样机像素折算到 390dp 宽的屏。与 v3 §3.2 采用同一方法，本稿复采做了一次交叉验证。

**浅色（① 对话列表 / ② 会话页）**

| 取值 | 采样区域 | 本次复采中位 | 采用值（= v3 基准） |
|---|---|---|---|
| `page` | ① 列表底部空白 | `#FAFAFA` | `#FAFAFA` |
| `accent` | ① 右上 `+ New` 胶囊 | `#5F80F1` | `#5E80F1` |
| `surfaceAlt` | ① Cloud 行高亮 | `#F5F5F5` | `#F5F5F5` |
| `surfaceSunken` | ① 搜索框 | `#EFEFEF` | `#EFEFEF` |
| `surface`（卡片） | —（本次未单独复采） | —（取自 html 草案 `--card`） | `#FFFFFF` |
| `bubbleIn` | ② 左气泡（That's fine） | `#EBEBEB` | `#EBEBEB` |
| `bubbleOut` | ② 右气泡（We can meet?） | `#CFD8F1` | `#CFD8F2` |
| `radiusBubble` | ② 气泡圆角 | 18–20dp（v3） | **20**（采样区间的上限，更接近封面观感） |
| `textPrimary` / `textSecondary` / `textTertiary` | ① 会话名 / 预览 / 时间 | v3 记录 `#14171F` / `#7B7B7B` / `#B2B2B2`（本次复采噪声大，采用 v3 值） | 同左 |
| `divider` | html `--line` | `#ECEEF3` | `#ECEEF3` |

**深色（③ 个人资料页 / ④ 音乐播放器）**

| 取值 | 采样区域 | 本次复采中位 | 采用值 |
|---|---|---|---|
| `page` | ③ 卡片间隙 | `#232323` | `#232323` |
| `surface` | ③ 卡片主体 | `#373737` | `#373737` |
| `surfaceRaised` | ③ MEDIA 选中胶囊 | `#4B4B4B` | `#4B4B4B` |
| `accent` | ③ FAB（蓝紫像素中位） | `#95ADFB` | `#90A8F8`（v3 基准） |
| `onAccent` | ③ FAB 图标（最暗 5%） | ≈`#172233` | `#14171F` |
| `radiusCard` | ③ 卡片圆角 | 24–28dp（v3） | **24** |
| `bubbleIn` / `bubbleOut` | —（封面**没有深色聊天截图**） | — | 派生：`#373737` / `#444B63`，**待校准** |
| `textPrimary` / `textSecondary` | ③ 大字 / online | v3 记录 `#FFFFFF` / `#A0A0A0` | 同左 |

派生规则写进样例的 `description` 与 `pendingCalibration`（`Cover-Dark.hctheme.json` 里列了 11 个派生 token）；等用户补「深色聊天页 / 输入栏 / 底部导航 / 弹层」截图后，按 v3 §3.4 的待补截图清单替换，不改 schema。

**对比度自检（校验器输出；括号是阈值）**

| 组合 | Light | Dark |
|---|---|---|
| `textPrimary` / `page`（≥7.0） | 17.17 | 15.72 |
| `textSecondary` / `page`（≥4.0） | 4.06 | 6.01 |
| `textTertiary` / `page`（≥1.8） | 2.03 | 3.77 |
| `onAccent` / `accent`（≥3.0） | 3.60 | 7.80 |
| `bubbleInText` / `bubbleIn`（≥4.5） | 15.03 | 11.90 |
| `bubbleOutText` / `bubbleOut`（≥4.5） | 12.59 | 8.63 |
| `textPrimary` / `surfaceRaised`（≥4.5） | 17.92 | 8.72 |

> 浅色 `onAccent` 3.60 只到 3:1 级别（`+ New` 白字在 `#5E80F1` 上的真实比例），与 Cover 一致；按 v3 建议只用于加粗按钮文字。`textSecondary` 4.06 略低于 4.5，提示级。

**两份样例的差异点（其余见附录 B / C 全文）**

| 项 | Cover-Light | Cover-Dark |
|---|---|---|
| `id` / `appearance` | `cover.light` / `light` | `cover.dark` / `dark` |
| `tokens` 数量 | 44（全量） | 44（全量） |
| `components` | 12 个组件覆盖：`settings.card`、`settings.inputRow`、`settings.bottomAction`、`widget.messageBubble`、`widget.homeListCard`、`widget.homeListCard.profile`、`widget.floatingFooter`、`widget.floatingTopBar`、`widget.quickToolbar`、`widget.homeTopMenu`、`widget.contextMenu`、`widget.floatingBottomBar` | 同左，气泡文字改白 |
| `scenes` | `chat`（气泡色 + 尾角）、`settings`（页面边距 + 表面色） | 同左，气泡色改 `#373737` / `#444B63` |
| `pendingCalibration` | `bubbleTailRadius`、`radiusControl` | 11 个派生色（`surfaceAlt`、`surfaceSunken`、`textTertiary`、`accentSoft`、`bubbleIn`、`bubbleOut`、`divider`、`danger`、`success`、`glassTint`、`onAccent`） |

**`components` 中的「现状保持」项（保证不改变 B 端默认值）**

| componentId | 覆盖（Light / Dark 相同） | 来源（现状默认） |
|---|---|---|
| `widget.messageBubble` | `refractionLevel: 0`、`dispersion: false` | `MessageBubbleSettings.DEFAULT_LIQUID_REFRACTION = 0` |
| `widget.homeListCard` | `refractionLevel: 0`、`radiusCard: 24` | `HomeListCardSettings.DEFAULT_REFRACTION = 0`，`DEFAULT_CORNER_RADIUS = 48` → 主题改为 24（v3 §4B 对齐 24dp 卡语言） |
| `widget.floatingFooter` | `refractionLevel: 30`、`radiusControl: 24` | `FloatingChatFooterSettings.DEFAULT_REFRACTION = 30` |
| `widget.floatingTopBar` | `refractionLevel: 14` | `FloatingChatTopBarSettings.DEFAULT_REFRACTION = 14` |
| `widget.quickToolbar` | `refractionLevel: 12`、`glassAlpha: 28` | `QuickToolbarSettings.DEFAULT_REFRACTION = 12`、`DEFAULT_GLASS_ALPHA = 28` |
| `widget.homeTopMenu` / `widget.contextMenu` | `refractionLevel: 14` | `HomeTopMenuSettings.DEFAULT_REFRACTION = 14`、菜单默认 14 |
| `widget.floatingBottomBar` | `blurLevel: 8` | `FloatingBottomBarSettings.DEFAULT_BLUR_RADIUS = 8` |

### 2.9 主题包与代码的边界

| 放进主题包（数据） | 留在代码（不发散） |
|---|---|
| 颜色值、圆角、玻璃强度（blur/alpha/refraction/dispersion/描边/高光/阴影） | 布局结构、View 树顺序、内边距方向 |
| 描边、字号、间距 | 动画曲线与时序（现有 90/210ms tween 等） |
| 组件级 / 场景级覆盖（只限 18 个 componentId、5 个 sceneId） | Hook 定位、类名、方法签名、资源 id、DexKit 查询 |
| `reference.image` 等元数据（仅展示） | 图片气泡 14 槽位等**资源**（`MessageBubbleStore` 的图片文件） |
| `pendingCalibration`、`tags` 等作者标记 | 功能开关（`enable`）、位图处理（圆角头像的 `RoundAvatarBitmapProcessor`） |
| | 模糊/折射算法（3-pass blur + AGSL）、性能档位 |

**硬规则（校验器强制，不只是文档约定）**

1. `tokenValue` 只能是「颜色字符串 / 数值 / 布尔」三种原子类型；不允许对象、数组、`$ref`、表达式、模板。
2. token 名必须在 `HchatTokenRegistry` 里（未知键忽略），数值必须在范围内（钳制）。
3. `components` 的键必须是 18 个 componentId 之一；`scenes` 必须是 5 个 sceneId 之一 —— 因此主题包里**写不进**任何宿主类名或资源名。
4. 自由文本字段（`name` / `author` / `description` / `tags` / `reference.*`）只作展示，**从不被解析成代码或路径**；`reference.image` 只作为字符串展示（不加载远程图）。
5. 主题包不能带来可执行内容：没有脚本字段、没有 URL 下载、没有 Intent。
6. 新增 token 需改 `HchatTokenRegistry` + 发版；主题包可以用 `requires.moduleVersionCode` 声明「至少需要哪个模块版本」。

**「新增 token」的治理流程（维护期用）**

1. 在 `HchatTokenRegistry` 增加一条（名称、类型、范围、浅/深默认值、消费方）。
2. 在对应组件/执行器里改为读该 token；默认值必须**等于改前行为**（否则属于行为变更，单独 PR）。
3. 文档 §2.3.3 表补一行；旧主题包因为缺该 token 自动走默认 → 无感。

---

## 3. 适配层架构设计

### 3.1 分层总览

```mermaid
flowchart TD
  subgraph SRC["L0 主题包来源（HchatThemeRepository）"]
    A1["内置 assets/themes/*.hctheme.json"]
    A2["用户导入 Hchat/themes/*.hctheme.json"]
    A3["在线索引（manifest + sha256）"]
  end

  A1 --> P1
  A2 --> P1
  A3 --> P1

  P1["L1 HchatThemeParser + HchatThemeValidator<br/>JSON → HchatThemePack + ThemeReport"]
  P1 --> P2["L2 HchatThemeResolver<br/>extends 链 · variants · components · scenes → ResolvedTheme"]
  P2 --> P3["L3 HchatThemeStore（StateFlow）+ LocalHchatTheme"]

  P3 --> C1["L4 A 端 Compose 控件<br/>SettingsCard / SwitchRow / GlassStyleSection …"]
  P3 --> L5["L5 原界面接管层（执行器）<br/>ThemeAware 注册表 + 版本适配 + 失败回退"]

  L5 --> B1["MessageBubbleRenderer"]
  L5 --> B2["FloatingChatFooter / TopBar / ContextMenu / QuickToolbar"]
  L5 --> B3["HomeListCard / HomeTopMenu / BottomBar / Avatar"]
  C1 --> UX1["模块内设置页（Compose）"]
  B1 --> HOST[("微信原生 View / Drawable")]
  B2 --> HOST
  B3 --> HOST
```

| 层 | 一句话职责 | 输入 → 输出 |
|---|---|---|
| L0 仓库 | 找到主题包并去重、排序（内置 / 用户 / 在线） | `id/目录` → `ThemeEntry`（含来源、路径、sha256、大小） |
| L1 解析校验 | JSON → 不可变 `HchatThemePack`；同时产出 `ThemeReport` | 字节 → `HchatThemePack + ThemeReport` |
| L2 解析合并 | 继承链 + 变体 + 组件 + 场景 → 单一可查询的 `ResolvedTheme` | `(packId, appearance)` → `ResolvedTheme` |
| L3 注入 | 进程级单例 + Compose `LocalHchatTheme`；主题变化时通知两端的读者 | prefs 变化 → 新 `ResolvedTheme` 广播 |
| L4 组件渲染 | A 端控件按「组件 id + token」取值；B 端把 token 编译成现有 `*Style/*Params` 参数类 | `ResolvedTheme` → `Color/Dp/Int/Bool` 或 `LiquidGlassCardStyle` |
| L5 接管层（执行器） | 把样式套到微信原生 View 上；并负责「哪一个版本用哪条锚点 / 失败如何回退」（第 4 章） | 样式 + 宿主版本 → `apply() / revert()` |

### 3.2 各层职责与接口（建议新建包 `h/Hchat/ui/theme/`）

| 文件（建议） | 职责 | 关键点 |
|---|---|---|
| `HchatTokenRegistry.kt` | 44 个 token 的名字、类型、范围、默认值（浅/深）、消费方；componentId / sceneId 枚举 | **唯一真源**；新增 token 只在这里改（§2.9） |
| `HchatThemePack.kt` | 不可变模型：`tokens / components / scenes / variants`；`ThemeReport` | 运行时不再碰 JSON |
| `HchatThemeParser.kt` | JSON → 模型；字段级容错（未知字段 warn） | 用 `org.json`（仓库已有），不新增依赖 |
| `HchatThemeValidator.kt` | 类型 / 范围 / 对比度 / 引用 / 继承环 / 大小 | fatal / warn / info 三级（§2.7） |
| `HchatThemeResolver.kt` | 取父链、合并变体与三层覆盖；输出 `ResolvedTheme` | 纯函数，便于单测；结果按 `(packId, version, appearance)` 缓存 |
| `HchatThemeRepository.kt` | 内置 assets、`Hchat/themes/` 用户目录、在线索引 | 同 id 去重规则（§3.6） |
| `HchatThemeStore.kt` | 进程单例：`StateFlow<ResolvedTheme>`；监听 `Hchat_theme_config`；对 B 端提供 `Listener` | 与 `HchatStorage` 的 `SharedPreferences` 兼容（`HchatStorage.preferences`，见 `preferences/HchatStorage.kt`） |
| `LocalHchatTheme.kt` | `compositionLocalOf<ResolvedTheme>` 默认值 = 内置默认 | 用动态 `compositionLocalOf`（主题变化时让读者重组），不用 `staticCompositionLocalOf` |
| `HchatSlotBinding.kt` | 执行器读取入口：`theme.color("surface", "settings.card")` / `.dp(...)` / `.bool(...)` | 带 component/scene 默认参数的便捷重载 |
| `HchatThemeLegacyMap.kt` | legacy prefs → 槽位 的映射表 + 迁移器（§3.7） | 只读老键；写 override |

**核心接口草图（示意，非最终签名）**

```kotlin
// ui/theme/HchatThemePack.kt
internal data class HchatThemePack(
    val id: String,
    val name: String,
    val version: String,
    val appearance: Appearance,                       // LIGHT / DARK / BOTH
    val extendsId: String?,
    val tokens: Map<String, HchatTokenValue>,         // L1
    val components: Map<String, Map<String, HchatTokenValue>>,   // L2
    val scenes: Map<String, SceneOverlay>,            // L3
    val variants: Map<Appearance, Map<String, HchatTokenValue>>,
    val pendingCalibration: List<String>,
    val report: ThemeReport
)

internal sealed interface HchatTokenValue {
    data class Color(val argb: Long) : HchatTokenValue
    data class Number(val raw: Float) : HchatTokenValue   // 单位由注册表决定：dp / sp / % / 无量纲
    data class Flag(val value: Boolean) : HchatTokenValue
}
```

```kotlin
// ui/theme/HchatThemeResolver.kt
internal class ResolvedTheme(
    val packId: String,
    val appearance: Appearance,
    private val resolved: Map<SlotKey, HchatTokenValue>,   // SlotKey = (token, component?, scene?)
    val report: ThemeReport
) {
    fun color(token: String, component: String? = null, scene: String? = null): Long
    fun dp(token: String, component: String? = null, scene: String? = null): Float
    fun int(token: String, component: String? = null, scene: String? = null): Int
    fun bool(token: String, component: String? = null, scene: String? = null): Boolean
}

internal object HchatThemeResolver {
    fun resolve(pack: HchatThemePack, parents: List<HchatThemePack>, appearance: Appearance): ResolvedTheme
    fun builtinDefault(appearance: Appearance): ResolvedTheme      // 未选主题时的默认
}
```

```kotlin
// ui/theme/HchatThemeStore.kt
internal object HchatThemeStore {
    interface Listener { fun onThemeChanged(theme: ResolvedTheme) }

    fun init(context: Context)                       // 幂等：读 prefs、注册 OnSharedPreferenceChangeListener
    fun current(): ResolvedTheme = currentFlow.value
    val currentFlow: StateFlow<ResolvedTheme>
    fun setPack(appearance: Appearance, packId: String?)   // 写 prefs，由监听触发 refresh
    fun addListener(listener: Listener): AutoCloseable     // B 端执行器注册；卸载时 remove
    private fun refresh()                            // 读 pack + legacy override → resolve → 发新值
}
```

```kotlin
// ui/theme/LocalHchatTheme.kt（注入点就在现有 CompositionLocalProvider 旁边）
internal val LocalHchatTheme = compositionLocalOf<ResolvedTheme> {
    HchatThemeResolver.builtinDefault(Appearance.LIGHT)      // 预览/未注入时兜底，不崩
}

@Composable
internal fun HchatMiuixTheme(context: Context, content: @Composable () -> Unit) {
    val theme = LocalHchatTheme.current
    MiuixTheme(colors = theme.toMiuixColors(), content = content)   // ← 取代 UI/MiuixSettingsPage.kt:2899 的 lightColorScheme()/darkColorScheme()
}
```

**注入点（照现有结构改一行，不改导航）**：`UI/MiuixSettingsPage.kt:1230-1234` 已有

```kotlin
CompositionLocalProvider(
    LocalNavigationEventDispatcherOwner provides owner,
    LocalSettingsBackHandlerRegistry provides settingsBackHandlers
) {
    HchatMiuixTheme(activity) { ... }
}
```

在 `CompositionLocalProvider` 里追加 `LocalHchatTheme provides theme`（`theme` 来自 `HchatThemeStore.currentFlow.collectAsState()`），其余不动。`HchatTheme` 变了 → `LocalHchatTheme` 值变 → 读了它的 Composable 重组（`compositionLocalOf` 的读跟踪是动态的，只重组读点，不整页重建）。

> **待确认**：`top.yukonga.miuix.kmp.theme` 的 `Colors` 是否支持 `copy(...)` 或具名参构造。本次只读到调用形式 `lightColorScheme()` / `darkColorScheme()`（`UI/MiuixSettingsPage.kt:2900-2904`），未读 AAR 源码；若不能 `copy`，退路是「在 `toMiuixColors()` 里先用库函数拿默认 `Colors`，再按公开字段逐个赋值（需先看 0.9.4 的 `Colors` 字段）」。不影响本设计的分层。

### 3.3 Hchat 现状落位：每个现有文件如何迁到主题层

> 「现状证据」列全部来自本次只读副本（行号可回附录 A 核对；字节数与 v3 一致）。「估算」列是人日（±30%）。

**A 端（设置界面）**

| 文件 | 现状证据 | 迁移到主题层的方式 | 期 | 估算 |
|---|---|---|---|---|
| `UI/MiuixSettingsPage.kt`（16,110 行 / 754,522 B） | `HchatMiuixTheme` `:2899`（直接 `lightColorScheme()`/`darkColorScheme()`，无 token）；`MainSettingsPage` `:2910`；`practicalFeatureGroups` `:3125`，美化分组 `:3208`（15 个 `filterByIds`）；`FeatureSettingsPage` `:4663`；`HchatConfigBackup` `:2649`，`prefsNames` `:2660-2730` | ① `HchatMiuixTheme` 改读 `LocalHchatTheme`；② 美化分组加一个「主题」入口（不在 15 项之内，避免破坏 v3 的 15 项计数）；③ `FeatureSettingsPage` 加 `theme` 分发；④ `HchatConfigBackup.prefsNames` 补 `Hchat_theme_config` / `Hchat_theme_overrides`（并建议补 6 个玻璃 prefs，见 §3.7 末尾） | P1/P2 | 1.5 |
| `UI/MiuixSettingsPagePages.kt`（9,597 行 / 419,624 B） | `PageScaffold` `:5205`；`SettingsCard` `:5279`（`cornerRadius = 18.dp`）；`SwitchRow` `:5292` / `:5324`（`12.sp` 副标题）；`InputRow` `:5408`（`RoundedCornerShape(10.dp)`）；`PopupChoiceRow` `:5435`；`ColorPickerRow` `:5462`；`ActionRow` `:6939`；`BottomActionBar` `:7408`；`InsetDivider` `:7917`（`start = 16.dp`）；`isDarkMode` `:9592` | 逐个组件改为「`LocalHchatTheme.current.color/dp(…, component="settings.xxx")`」；`SettingsCard` 的 `18.dp` → `radiusCard`；`SwitchRow` 的 `12.sp` → `fontSizeRowSubtitle`；`InsetDivider.start` → `dividerInset` | P2 | 2.0 |
| `UI/MiuixSettingsPageSections.kt`（22,427 行 / 1,050,632 B） | 6 个美化页：`MessageBubbleMiuixPage` `:1965`、`MessageTextColorMiuixPage` `:2444`、`ChatTimeStyleMiuixPage` `:2575`、`HideChatAvatarMiuixPage` `:2683`、`RoundAvatarMiuixPage` `:2733`、`CustomFriendAvatarMiuixPage` `:2821`；`FeatureListCard` `:10035`；`FeatureGroupRow` `:10058`；手写 `Slider` `:2788` | 6 个页面整体迁出到 `ui/beauty/`（不改业务逻辑）；`FeatureListCard`/`FeatureGroupRow` 改读 `settings.groupRow` token（v3 的「圆形图标 + 状态标签」也放这里） | P2/P3 | 3.0 |
| `UI/HomeGlassMiuixPages.kt`（906 行 / 50,734 B） | `HomeTopMenuMiuixPage` `:33`、`HomeListCardMiuixPage` `:227`、`GlassSliderRow` `:875` | 两个页面按 v3 拆子页（列表/我的资料/个人资料/长按菜单）；`GlassSliderRow` 并入统一 `GlassStyleSection` | P3 | 1.5 |
| `UI/FloatingChatFooterMiuixPage.kt`（476 行 / 26,801 B） | 页面 `:31`、`FloatingFooterSliderRow` `:445` | 换 `GlassStyleSection(componentId="widget.floatingFooter")`；按 v3 拆「底栏样式 / 长按菜单」 | P3 | 1.0 |
| `UI/FloatingChatTopBarMiuixPage.kt`（291 行 / 14,781 B） | 页面 `:31`、`FloatingTopBarSliderRow` `:260` | 同上（`widget.floatingTopBar`） | P3 | 0.5 |
| `UI/QuickToolbarMiuixPage.kt`（466 行 / 22,937 B） | 页面 `:45`、`QuickToolbarSliderRow` `:379` | 同上（`widget.quickToolbar`） | P3 | 0.5 |
| `UI/CustomBottomBarMiuixPage.kt`（490 行 / 22,182 B） | `CustomBottomBarMiuixPage` `:39`、`FloatingBottomBarMiuixPage` `:289`、两处手写 `Slider` `:401` / `:461` | 手写滑杆并入 `GlassStyleSection`；页面读 `widget.floatingBottomBar` / `widget.customBottomBar` | P3 | 1.0 |
| `UI/HomeTextColorMiuixPage.kt`（122 行 / 4,925 B） | 页面 `:25`（只有 2 个 `ColorPickerRow`，无玻璃参数） | 只接公共控件 token，页面不动 | P3 | 0.25 |
| `UI/ConversationTabsMiuixPage.kt`（354 行） | 不在美化分组，但同一套玻璃滑杆（v3 §2.2 注） | 顺手并到 `GlassStyleSection`（可选） | P3 | 0.5 |

**B 端（微信内渲染 / 执行器）**

| 文件 | 现状证据 | 迁移到主题层的方式 | 期 | 估算 |
|---|---|---|---|---|
| `UI/liquid/LiquidGlassCardDrawable.kt`（35,314 B） | `LiquidGlassCardStyle` `:33`；`LiquidGlassCardDrawable` `:57`；`styleProvider: (() -> LiquidGlassCardStyle)?` `:63`；`rimPaint.strokeWidth` `:97`；`isDark` 填色 `:409/:411`；`rimColors` `:462`；`peakAlpha` `:355` | `LiquidGlassCardStyle` 增加 `tintArgb / rimArgb / strokeWidthDp / highlightScale / shadowScale`（带默认值 = 现行常量）；调用方用主题值构造；`styleProvider` 已支持「每帧取最新 style」，无需重绑 | P3 | 1.5（与下行合计） |
| `UI/liquid/ChatLiquidGlassSurface.kt`（50,033 B） | `ChatLiquidGlassParams` `:95`；`chatLiquidGlassSpecular` `:101`；`rememberChatLiquidGlassRimBrush` `:158` | `blurLevel`/`refractionLevel`/`dispersion` 来自主题；`glassHighlight` 作为高光 alpha 系数；不改 AGSL 算法 | P3 | 0.5 |
| `ITEMS/messagebubble/MessageBubbleFeature.kt`（1,500 行） | `MessageBubbleRenderer` `:68`；`liquidPrefListener` `:88`（只监听 `message_bubble_liquid_` 前缀）；`BUBBLE_VIEW_RESOURCES` `:1495` | 样式来源改「theme（组件 `widget.messageBubble`）→ override → legacy」；新增左右底色（`bubbleIn`/`bubbleOut`）与尾角（`bubbleTailRadius`）落到 `LiquidGlassCardStyle`；监听器在 key 前缀外再挂 `ThemeStore` | P3 | 2.0 |
| `ITEMS/homelistcard/HomeListCardFeature.kt`（4,218 行） | `HomeListCardRuntime` `:85`；`LauncherListCardController` `:477`；`updateConfig` `:538` / `:2755` | 4 组配置（列表 / 菜单 / 我的资料 / 个人资料）分别取 `widget.homeListCard*` 组件 token；保留既有 `updateConfig` 热更新 | P3 | 1.5 |
| `ITEMS/floatingchatfooter/FloatingChatFooterController.kt`（2,023 行） | `FloatingChatFooterController` `:125`；`updateConfig` `:302`；`ChattingContent` 查找 `:1211` | `FloatingChatFooterConfig` 的玻璃字段来自主题（`widget.floatingFooter`）；`updateConfig` 由 `ThemeStore.Listener` 触发 | P3 | 1.5（含下两行） |
| `ITEMS/floatingchatfooter/FloatingContextMenuController.kt`（1,183 行） | `FloatingContextMenuController` `:114`；`PopupMenuGlassSession` `:464` | 菜单参数来自 `widget.contextMenu` | P3 | 同上 |
| `ITEMS/floatingchattopbar/FloatingChatTopBarController.kt`（2,518 行） | 控制器 `:105`；`updateConfig` `:324`；标题容器注释 `:1727` | 同 footer；`widget.floatingTopBar` | P3 | 1.0 |
| `ITEMS/quicktoolbar/QuickToolbarOverlay.kt`（1,047 行） | `QuickToolbarOverlay` `:92`；`updateConfig` `:240` | `widget.quickToolbar` | P3 | 0.5 |
| `ITEMS/hometopmenu/HomeTopMenuFeature.kt`（276 行） | `HomeTopMenuRuntime` `:51` | `widget.homeTopMenu` | P3 | 0.5 |
| `ITEMS/custombottombar/CustomBottomBarContent.kt`（430 行）+ `UI/FloatingBottomBar.kt`（24,637 B） | `MiuixTheme(colors = …)` `:116`；`CustomBottomBarRuntime` `CustomBottomBarFeature.kt:132` | `widget.customBottomBar` / `widget.floatingBottomBar`；替换 `MiuixTheme(colors = darkColorScheme()/lightColorScheme())` 为同一套 `theme.toMiuixColors()` | P3 | 0.5 |
| 头像类（`roundavatar` / `hideavatar` / `customfriendavatar`） | `RoundAvatarRuntime` `RoundAvatarFeature.kt:63` | 无样式 token（仅 A 侧换控件），`widget.avatar.round` 预留 | — | 0 |

**B 端 7 个 `*Settings` 的 `DEFAULT_*` 常量**（分布在 6 个文件：`MessageBubbleSettings`、`FloatingChatFooterSettings`、`FloatingChatTopBarSettings`、`HomeListCardSettings`、`QuickToolbarSettings`、`HomeTopMenuSettings`，以及和 `CustomBottomBarSettings` 同在 `CustomBottomBarSettings.kt` 的 `FloatingBottomBarSettings`）：

- 保留常量名与值不变（大量代码引用它们做 `normalize*` 与 `reset*`；v3 已确认 `reset*` 会写回 `DEFAULT_*`）。
- 新增 `HchatThemeDefaults` 让 `HchatTokenRegistry` 的默认值在**单测里逐个等于**这些常量（含 `refractionLevel` 的逐组件差异 → 由内置 `components` 覆盖表承担，才能做到「不选主题 = 现状」）。
- `resetXxxStyle(prefs)` 的语义改为「清除 override，回到跟随主题」；只在用户点「重置」时触发。

> **为什么不把 `Settings.read()` 直接删掉**：全部 `Settings.read()` 都被 `FeatureSettingsProvider` / 监听器 / `reset*` 引用（v3 已列出调用面）。改法是在 `read()` 里把默认值来源换成「theme → override → DEFAULT」三级（`EffectiveStyle`），旧键仍参与读取（§3.7）。

**对 v3 四个「现状问题」的对应**

| 现状问题（v3） | 本设计的处理 |
|---|---|
| 3 个超大设置页文件（22,427 / 16,110 / 9,597 行） | 样式取值从页面剥离到 `ui/theme` + `ui/beauty`；页面代码只留业务与布局（15 页先迁出，`featureSettingsPage` 分发表保持原样） |
| 4 套玻璃滑杆 + 2 处手写（`HomeGlassMiuixPages.kt:875` / `FloatingChatFooterMiuixPage.kt:445` / `FloatingChatTopBarMiuixPage.kt:260` / `QuickToolbarMiuixPage.kt:379` + `CustomBottomBarMiuixPage.kt:401,461` + `MiuixSettingsPageSections.kt:2788`）；`onValueChangeFinished` 82 处 / 7 文件 | 统一成 1 个 `GlassStyleSection(componentId, state)`（含重置）；滑杆范围与默认值来自 `HchatTokenRegistry`，不是各页硬编码 |
| 55 处玻璃参数复制（v3 统计，8 个 A 侧文件；本次按关键词复核：「模糊」出现在 8 个设置页文件、46 行，量级一致） | 玻璃参数只存在于 `HchatTokenRegistry`（默认）+ 主题包 `components`（覆盖）两处；页面里只剩 `componentId` 字符串 |
| `HchatMiuixTheme` 无 token、`miuix-preference` / `miuix-squircle` 已打包未用 | `HchatMiuixTheme` 改由 `ResolvedTheme` 生成；`squircle` 可在 P2 先用于 `BeautyPreviewCard` 试点（v3 建议）；`preference` 可留给 P4 可视化编辑器的表单（可选，不作硬性依赖） |

### 3.4 迁移顺序与工作量

**顺序（先底层、后页面、最后 B 端）**

1. **令牌先落地**：`HchatTokenRegistry` + 内置默认（值 = 现状常量）→ 此时不改任何 UI，先上单测把「默认值 == 现状」锁死。
2. **`HchatThemePack` / Parser / Validator / Resolver**（纯函数，可单测，不依赖 Android 运行环境的部分尽量做成纯 Kotlin）。
3. **`HchatThemeStore` + `LocalHchatTheme`**，`HchatMiuixTheme` 换 `toMiuixColors()`：A 端设置页立刻吃到基础色板（应无 B 端变化）。
4. **公共控件**（`SettingsCard` 等 8 个）→ 逐个换 token；每换一个跑一次设置页 smoke。
5. **4 套滑杆 → `GlassStyleSection`**（先换 `FloatingChatTopBarMiuixPage`，再 footer，再 quickToolbar，最后 homeGlass；v3 的第一批试点建议从顶栏页开始）。
6. **15 个美化页迁出并拆子页**（先气泡 / 悬浮底栏 / 顶栏 / 自定义底栏 / 快捷工具栏 / 列表栏 / 首页文字）。
7. **B 端执行器**接主题（先 `LiquidGlassCardDrawable` 加字段 → messageBubble → footer/topbar/quickToolbar → homeListCard/homeTopMenu → bottomBar）。
8. **内置主题** `Cover-Light` / `Cover-Dark` 与默认选择策略（默认跟浅/深各选哪个包，产品决策，见 §6）。
9. **适配模型**（AnchorSlot / 候选规则 / 命中报告 / 体检 / 安全模式）最后上，因为它依赖「槽位 → 组件」的固定映射。
10. **外部主题包**（导入/在线/编辑器）放 P4，等前面 API 稳定。

**工作量汇总（粗估，±30%）**

| 阶段 | 内容 | 估算（人日） |
|---|---|---|
| P1 骨架 | Registry 1.0 + Parser/Validator 2.5 + Resolver 2.0 + LegacyMap/迁移器 1.5 + `HchatMiuixTheme` 0.5 | 7.5 |
| P2 加载与注入 | Store/CompositionLocal 1.5 + Repository 2.0 + 主题设置页 2.0 + 公共控件 2.0 + 滑杆收口 3.0 + 入口/备份 0.5 | 11.0 |
| P3 内置主题 + B 端 + 适配 | 15 页迁出 3.0 + 其余美化页 2.0 + Drawable/Surface 1.5 + 气泡 2.0 + 6 组执行器 5.0 + 内置包 1.0 + 适配模型 3.5 | 18.0 |
| P4 外部主题包 | 导入导出 1.5 + 在线更新 1.5 + 可视化编辑 4.0 + 分享 0.5 | 7.5 |
| 跨期：单测 + 真机回归 | 每期各自验收里跑，统一 4.0 | 4.0 |
| **合计** | | **≈ 48 人日（±30%）** |

### 3.5 主题如何即时生效（不重启微信）

**两端共同的前置**：主题选择的真相只有一处 —— `Hchat_theme_config`（prefs）。

| prefs 键（`Hchat_theme_config`） | 值 | 含义 |
|---|---|---|
| `theme.pack.light` | string / 缺省 | 浅色模式使用哪个主题包 `id`（缺省 = 内置默认） |
| `theme.pack.dark` | string / 缺省 | 深色模式使用哪个主题包 `id` |
| `theme.migrated.v1` | int（0/1） | 迁移器是否已跑过（§3.7） |
| `theme.last_report` | string | 最近一次校验报告的摘要（给「主题」页展示） |

用户自定义的槽位覆盖另存 `Hchat_theme_overrides`（键 = `<componentId>.<token>`，值按 `HchatTokenRegistry` 的类型用不同 prefs 类型存），**不与主题包混写**。

**A 端（Compose）生效链路**

1. 用户在「主题」页点选 `Cover Light` → `HchatThemeStore.setPack(light, "cover.light")` 写 `Hchat_theme_config`。
2. `HchatThemeStore` 的 `OnSharedPreferenceChangeListener`（同仓已有 26 个 items 文件用这个模式；如 `FloatingChatFooterFeature.kt:121` `preferenceListener`）在主线程回调 → `refresh()`：
   - Repository 取包（已解析的 `HchatThemePack` 有内存缓存）→ Resolver 合并（纯内存，44 token 量级）→ 新 `ResolvedTheme`。
3. `currentFlow.value = new` → 根部的 `collectAsState()` 拿到新值 → `LocalHchatTheme provides new` → 读取者重组。
4. 设置页本身（`MainSettingsPage` 由 `configVersion` 驱动 `remember(configVersion)`，见 `UI/MiuixSettingsPage.kt:2926`）不需要重启；如果主题页之外还有依赖 `configVersion` 的缓存，把它换成读 `LocalHchatTheme.current.packId` 更精确（可选）。

**B 端（微信原生 View / Drawable）生效链路**

1. B 端执行器启动时 `HchatThemeStore.addListener(...)`（生命周期与现有 `prefs.registerOnSharedPreferenceChangeListener` 相同：`FloatingChatFooterFeature.kt:154` 注册 / `:298` 反注册）。
2. 主题变化 → 执行器重建自己的 `*Config`：`EffectiveStyle` 三级取值 = **override（用户）→ theme（组件+场景）→ legacy DEFAULT**。生成的新 config 交给已有的 `updateConfig(config)`：
   - `FloatingChatFooterController.updateConfig` `:302`
   - `FloatingChatTopBarController.updateConfig` `:324`
   - `HomeListCardRuntime.updateConfig` `:538`（以及 `:2755`）
   - `QuickToolbarOverlay.updateConfig` `:240`
3. 消息气泡：`LiquidGlassCardDrawable` 的构造参数 `styleProvider: (() -> LiquidGlassCardStyle)?`（`:63`）允许**每次 draw 现取 style**；主题变化时只需让当前活跃气泡 `invalidate()`（现有 `liquidPrefListener` `:88` 已是这个模式：主线程 post → `v.invalidate()`，或 `applyLiquidBubblePadding` 后 `requestLayout`）。
4. 复用的 Drawable 字段（`tintArgb` / `rimArgb` / `strokeWidthDp` / `highlightScale` / `shadowScale`）在 `ensureShaders` 的 `style.hashCode()` 缓存键里自然参与（`:383` 附近 `cachedStyleHash = style.hashCode()`），换值即重算 shader，无需重绑 ViewHolder。

**为什么不会触发「样式版本重置」**

- 现有 `*Settings.read()` 在 `KEY_STYLE_VERSION < CURRENT_STYLE_VERSION` 时调 `resetVisualStyle(prefs)`（如 `FloatingChatTopBarSettings.read` 第 1 行逻辑、`FloatingChatFooterSettings.read`），它写的是 legacy 键。
- 主题值**不进 legacy 键**；`CURRENT_STYLE_VERSION` 升级只会重置 legacy 默认（而此刻它们本来就该等于「跟随主题」），`Hchat_theme_overrides` 与主题选择不受影响。→ 主题切换不会因为版本门被重置。

**延迟预算**

| 步骤 | 预期 | 备注 |
|---|---|---|
| prefs 写入 → 监听回调 | < 1 帧 | FastKV（`HchatStorage` 用 `io.fastkv.FastKV`：`HchatStorage.kt:6` import、`:46` `FastKV.Builder(...).build()`）的 `apply()`/commit 语义 **待确认**（是否需要 `commit()` 同步） |
| 解析 + 合并（缓存命中） | < 5 ms | 44 token；深合并在包加载时已完成，refresh 只做覆盖表替换 |
| Compose 重组 | 1 帧 | 只重组的读点：`LocalHchatTheme` 的读者 |
| B 端 `updateConfig` | < 1 帧 | 与现有滑杆即时生效同路径（v3 已验证该路径可用：`FloatingChatFooterFeature.kt:121` 起） |

### 3.6 主题包从哪来

| 来源 | 位置 / 通道 | 格式 | 优先级（同 `id` 冲突） | 说明 |
|---|---|---|---|---|
| **内置** | `app/src/main/assets/themes/*.hctheme.json` + `assets/themes/index.json`（`assets/` 目录已存在，当前有 `script_plugin_agent_guide.md` 等；见仓库 `app/src/main/assets/`） | 同 schema | 最低 | 随模块版本发布；不可编辑；`index.json` 列出 id / name / version / sha256，用于快速列表与完整性自检 |
| **用户导入** | `HchatStorage.storageDir(context)/themes/<id>.hctheme.json`（`storageDir` = `context.dataDir/Hchat`，`preferences/HchatStorage.kt:56`）；导入走 SAF（`contentResolver.openInputStream(uri)`，现有 `HchatConfigBackup.importFromUri` 就是这条路径，`UI/MiuixSettingsPage.kt:2763`） | 同 schema | 中（同 id 覆盖内置） | 导入前先跑 Validator；文件名用清洗后的 `id`；记录 sha256 + 导入时间；不覆盖其它 id |
| **在线更新** | 主题目录 manifest（`{id,name,version,sha256,url,minModuleVersion}`）+ 下载到用户目录 | 同 schema | 同「用户导入」 | 复用现有 `server/plugin-market/` 通道（仓库内已有，具体接口/签名方式**待确认**）；下载后必须 sha256 校验通过才落地；只做「用户确认后更新」，不静默替换用户已改的包 |

**细节约定**

- 读取顺序（列表）：用户目录 + 内置合并，按 `id` 去重（用户覆盖内置），列表项显示「来源」角标（内置 / 导入 / 在线）。
- 包体缓存：`HchatThemeRepository` 里按 `(id, version, sha256)` 缓存 `HchatThemePack`；磁盘不改、内存不重解析。
- 在线失败/离线：只影响「检查更新」，不影响已装主题。
- 导入限制：≤ 256 KB、`schemaVersion == 1`、`format == "HchatTheme"`、`extends` 必须能被解析（父包存在）。
- 安全：主题包是纯数据（§2.9 的硬规则由 Validator 强制），不执行任何脚本、不加载 `reference.image` 远程图、不写宿主设置。

### 3.7 老用户已保存的设置不丢（兼容映射）

**存储分层**

| prefs | 角色 | 说明 |
|---|---|---|
| 各功能原有 prefs（如 `Hchat_message_bubble_config`、`Hchat_floating_chat_footer_config` …） | **legacy 自定义值** | 一个键都不删、不改名、不改语义；继续被 `Settings.read()` 读 |
| `Hchat_theme_config` | 主题选择 + 迁移标记 | §3.5 的 4 个键 |
| `Hchat_theme_overrides` | 用户逐槽位覆盖 | 键 `<componentId>.<token>`；无键 = 跟随主题 |

**取值优先级（B 端与 A 端一致）**：`override（用户）> theme（主题包，含组件/场景）> legacy DEFAULT（内置）`。

**迁移算法（首次启动跑一次，`theme.migrated.v1 == 0`）**

```text
for (slot in HchatThemeLegacyMap.all):
    v = legacyPrefs[slot.prefsName].read(slot.key)        # 只读，不删
    if v == null: continue                                 # 没写过 → 跟随主题
    if normalize(v) == slot.legacyDefault: continue         # 写的是旧默认 → 视为没自定义
    overrides[slot.component + "." + slot.token] = normalize(v)   # 自定义 → 固化
theme.migrated.v1 = 1
```

- 迁移**只读**老键、**只写** `Hchat_theme_overrides`；老键保留 1 个以上版本后再评估清理。
- 老用户升级后的观感 = 升级前（每个自定义值都被 override 接住；未自定义的槽位跟随内置默认，而内置默认 = 现有常量）。
- 功能开关（`KEY_ENABLE` 等）**不进** override；仍然只由各功能页管理。
- 未迁移前的「脏数据」处理：`normalize` 复用现有 `normalize*` 函数（如 `MessageBubbleSettings.normalizeLiquidCornerRadius`），越界值先钳制再写 override。

**主要映射表（节选；完整表随 P1 的 `HchatThemeLegacyMap.kt` 落地）**

| 主题槽位（componentId.token） | legacy prefs（`PREFS_NAME`） | legacy key（常量） | 旧默认 |
|---|---|---|---|
| `widget.messageBubble.radiusBubble` | `Hchat_message_bubble_config`（`MessageBubbleSettings`） | `message_bubble_liquid_corner_radius`（`KEY_LIQUID_CORNER_RADIUS`） | 24（6–32） |
| `widget.messageBubble.blurLevel` | 同上 | `message_bubble_liquid_blur_radius` | 6（0–40） |
| `widget.messageBubble.refractionLevel` | 同上 | `message_bubble_liquid_refraction` | 0（0–36） |
| `widget.messageBubble.dispersion` | 同上 | `message_bubble_liquid_dispersion` | false |
| `widget.messageBubble.glassAlpha` | 同上 | `message_bubble_liquid_bg_alpha` | 24（0–100） |
| `widget.floatingFooter.radiusControl` | `Hchat_floating_chat_footer_config`（`FloatingChatFooterSettings`） | `corner_radius`（`KEY_CORNER_RADIUS`） | 24（8–28） |
| `widget.floatingFooter.blurLevel` | 同上 | `blur_radius` | 6 |
| `widget.floatingFooter.glassAlpha` | 同上 | `glass_alpha` | 24 |
| `widget.floatingFooter.refractionLevel` | 同上 | `refraction` | 30（0–36） |
| `widget.contextMenu.radiusMenu` | 同上 | `menu_corner_radius` | 24（8–32） |
| `widget.contextMenu.refractionLevel` | 同上 | `menu_refraction` | 14 |
| `widget.floatingTopBar.radiusControl` | `Hchat_floating_chat_topbar_config`（`FloatingChatTopBarSettings`） | `corner_radius` | 24（8–28） |
| `widget.floatingTopBar.refractionLevel` | 同上 | `refraction` | 14 |
| `widget.quickToolbar.radiusControl` | `Hchat_quick_toolbar_config`（`QuickToolbarSettings`） | `corner_radius` | 24（8–32） |
| `widget.quickToolbar.glassAlpha` | 同上 | `glass_alpha` | 28 |
| `widget.quickToolbar.refractionLevel` | 同上 | `refraction` | 12 |
| `widget.homeListCard.radiusCard` | `Hchat_home_list_card_config`（`HomeListCardSettings`） | `corner_radius` | 48（6–60） |
| `widget.homeListCard.profile.radiusCard` | 同上 | `profile_corner_radius` | 24 |
| `widget.homeListCard.contactProfile.radiusCard`（并到 `widget.homeListCard.profile` 或单列，**待确认**） | 同上 | `contact_profile_corner_radius` | 24 |
| `widget.homeTopMenu.radiusControl` | `Hchat_home_top_menu_config`（`HomeTopMenuSettings`） | `corner_radius` | 24（8–32） |
| `widget.floatingBottomBar.blurLevel` | `Hchat_custom_bottom_bar_config`（`FloatingBottomBarSettings`） | `custom_bottom_bar_blur_radius` | 8（0–40） |
| `settings.card.radiusCard` | （无 prefs：现状硬编码 `18.dp`，`Pages.kt:5279`） | — | 18 |
| `settings.inputRow.radiusInput` | （无 prefs：现状 `10.dp`，`Pages.kt:5408`） | — | 10 |

> 未列入映射的 legacy 键（`bottom_margin` / `side_margin` / `input_padding_*` / `top_margin` / `icon_size` / `bar_height` / `haptic_enabled` / `item_order` / 各 `enable` …）**不进主题包 v1**：它们属于「布局 / 交互 / 功能开关」，继续由原功能页管理（§5.2 的边界）。
> `message_bubble_liquid_text_color`（默认空 = 不指定字色）与 `MessageTextColorSettings` 的 4 个颜色键同理：语义是「文字颜色功能」，不映射到 `bubbleInText/OutText`（**待确认**，见 §6-4）。

**UI 行为（「跟随主题 / 已自定义」）**

- 设置页滑杆显示 `EffectiveStyle` 的值；若该槽位存在 override → 行尾显示 `已自定义` 小胶囊 + 「恢复跟随主题」按钮（清 override 键）；否则显示 `跟随主题`。
- 用户拖动滑杆 → 写 override（仍即时生效）；`重置` 按钮 → 清 override（不再调用 `resetXxxStyle(prefs)` 写 legacy 默认，或二者都做但 override 优先）。
- `GlassStyleSection` 顶部显示当前 `componentId` 对应的主题值摘要（如「气泡 20dp · 模糊 6 · 透明 24%」），一眼能看出「主题值 vs 我的值」。

**顺带发现（待确认）**：`HchatConfigBackup.prefsNames`（`UI/MiuixSettingsPage.kt:2660-2730`）**没有包含 6 个玻璃 prefs**（`Hchat_floating_chat_footer_config`、`Hchat_floating_chat_topbar_config`、`Hchat_home_list_card_config`、`Hchat_home_top_menu_config`、`Hchat_quick_toolbar_config`、`Hchat_custom_bottom_bar_config`；grep 该行区间只命中 `FloatingShortcutSettings.PREFS_NAME`）。这意味着「导出配置 / 导入配置」会丢这些设置。P2 里应一并补上（同时补 `Hchat_theme_config`、`Hchat_theme_overrides`），否则主题化后会出现「备份恢复后主题丢了、自定义也没了」。

---

## 4. 微信版本升级后的适配流程（SOP）

> 本章的「槽位」= **适配槽位 AnchorSlot**（微信内一处被接管的界面位置），与第 2 章的「主题槽位 ThemeSlot」（组件 token）不是同一个概念。
> 现状基础（本次只读核对）：`WeChatVersionApi.buildCacheKey`（`API/WeChatVersionApi.java:145-165`，键 = `packageName|versionName|versionCode|clientVersion|tinkerId|patchId|sourceLastModified|classLoaderHash`）、`DexCacheIdentity.sameRuntime`（`dexkit/DexCacheIdentity.kt:7-13`，比对前 7 段）、`DexMethodCache` 按 runtimeKey 存取、`DexInstallScheduler` 串行重试 6 次（`CORE/DexInstallScheduler.kt:21-22`）、`docs/FEATURE_FRAMEWORK.md:198/220` 的多版本横向验证约定（8.0.78 仅「登记、未验证」，已有验证记录不自动扩展）、`docs/AI_CODING_TUTORIAL.md:627-634` 的 versionCode 对照表（8.0.49=2600、8.0.58=2841、8.0.66=2980、8.0.68=3020、8.0.72=3100、8.0.74=3120、8.0.76=3140；8.0.80=3220 见 `UI/MiuixSettingsPage.kt:4749`）。
> 美化侧已有「按版本验证」的注释证据：`FloatingChatFooterController.kt:123` 与 `FloatingChatTopBarController.kt:103` 写「verified on WeChat 8.0.49 and 8.0.81 layout trees」，`QuickToolbarDexFinder.kt:204` 写「verified on 8.0.49 & 8.0.81」；`FloatingChatTopBarController.kt:1727-1728` 写标题容器 id 在 8.0.49 是 `0x7f090123`、8.0.81 是 `0x7f0a013b` —— 说明**资源 id 会随版本变，不能写死**。**待确认**：8.0.81 的 versionCode 与它是否已进支持表（文档里版本清单只到 8.0.78）。

### 4.1 版本适配模型

**四类对象**

| 对象 | 含义 | 例 |
|---|---|---|
| `Anchor` 锚点 | 取一条定位条件：类名后缀 / 方法签名 / 字符串字面量 / 资源名 / 视图结构 | `classSuffix: "LauncherUIBottomTabView"`、`resource: "bkl"`、`viewStructure: "row.root > bubble > TextView"` |
| `CandidateRule` 候选规则 | 「版本条件 + 一组锚点 + 动作」；挂在某个槽位上；同一槽位可挂多条 | `bubble.family`、`bubble.8200` |
| `AnchorSlot` 适配槽位 | 一个被接管的界面位置（13 个，见 §4.4） | `chat.bubble`、`home.bottomBar` |
| `VersionProfile` 版本档案 | 一个宿主版本的验证记录（`versionCode` + `fp` + 状态 + 日期） | `{versionCode: 3140, fp: "…", status: "verified"}` |

**13 个 AnchorSlot（本章统一编号，§4.4 的回归清单同序）**

| # | AnchorSlot | 关联功能（featureId） | 对应主题组件 | 失效回退 |
|---|---|---|---|---|
| 1 | `chat.bubble` | `message_bubble` | `widget.messageBubble` | 原生气泡背景 |
| 2 | `chat.bubble.text` | `message_text_color` | —（文字色，不属主题槽位） | 微信默认字色 |
| 3 | `chat.time` | `chat_time_style` | — | 微信默认时间 |
| 4 | `chat.inputHint` | `input_hint` | — | 微信原生 hint |
| 5 | `chat.footer` | `floating_chat_footer` | `widget.floatingFooter` | 原生 `ChatFooter` |
| 6 | `chat.footer.menu` | `floating_chat_footer`（`menu_*` 键） | `widget.contextMenu` | 原生弹层 |
| 7 | `chat.topbar` | `floating_chat_topbar` | `widget.floatingTopBar` | 原生 `ActionBarContainer` |
| 8 | `chat.quickToolbar` | `quick_toolbar` | `widget.quickToolbar` | 不显示覆盖层 |
| 9 | `home.list` | `home_list_card` | `widget.homeListCard` | 原生行背景 |
| 10 | `home.topMenu` | `home_top_menu` | `widget.homeTopMenu` | 原生菜单 |
| 11 | `home.text` | `home_text_color` | — | 微信默认字色 |
| 12 | `home.bottomBar` | `custom_bottom_bar` + `floating_bottom_bar` | `widget.customBottomBar` / `widget.floatingBottomBar` | 恢复原生 `LauncherUIBottomTabView` 子项 |
| 13 | `chat.avatar` | `hide_chat_avatar` / `round_avatar` / `custom_friend_avatar` | `widget.avatar.round`（预留） | 原头像 |

**主键：`versionCode` + 版本指纹 `fp`**

- 复用现有 `WeChatVersionApi` 的信息源（`versionName` / `versionCode` / `clientVersion` / `tinkerId` / `patchId`，见 `API/WeChatVersionApi.java` 的 `WeChatVersionInfo` 字段，`hooks/api/model/WeChatVersionInfo.kt:6`）。
- **指纹定义**：`fp = sha1("versionName|versionCode|clientVersion|tinkerId|patchId")` 取前 12 位十六进制。
  - 不含 `sourceLastModified`（APK 文件 mtime，随安装时间变，设备相关）与 `classLoaderHash`（进程相关）——这两段只用于 DexKit 缓存，不用于支持表（`DexCacheIdentity.sameRuntime` 用它比前 7 段）。
  - 为什么必须带 `clientVersion/tinkerId/patchId`：Tinker 热更新可在 `versionCode` 不变的情况下改代码（`WeChatVersionApi` 专门读这三项），只按 versionCode 会把热更后的宿主当成「已验证」。
- 解析顺序：①`profiles` 里有 `fp` 精确命中 → 用该档案的结论；② 没有 `fp` 命中但 `versionCode` 命中区间 → 用区间规则（状态按档案降级为 `known`）；③ 都不命中 → `unknown`（§4.5）。

**规则文件（建议：`app/src/main/assets/adaptation/beauty-slots.v1.json`，只读资产）**

```json
{
  "schemaVersion": 1,
  "generatedFor": "hchat-beauty",
  "slots": [
    {
      "id": "chat.bubble",
      "title": "消息气泡背景",
      "featureId": "message_bubble",
      "component": "widget.messageBubble",
      "impact": "只影响气泡底/圆角/玻璃；失效时回退原生气泡背景",
      "rules": [
        {
          "id": "bubble.family.49-81",
          "status": "verified",
          "priority": 10,
          "match": { "versionCodeMin": 2600, "versionCodeMax": 3199 },
          "anchors": [
            { "kind": "classSuffix", "value": "ChattingDataAdapterV3" },
            { "kind": "resource", "value": "bkl" },
            { "kind": "resource", "value": "bkg" }
          ],
          "action": "applyBubbleBackground"
        }
      ]
    }
  ],
  "profiles": [
    {
      "versionCode": 3140,
      "versionName": "8.0.76",
      "fp": "000000000000",
      "status": "verified",
      "verifiedAt": "2026-12-20",
      "hitSlots": "13/13"
    }
  ]
}
```

> 上面的 `fp` 与 `verifiedAt` 是**占位示例**，真实值由扫描生成（`hchat_adapt_scan.py` 写回）。

**候选规则字段**

| 字段 | 说明 |
|---|---|
| `id` | 规则唯一名（建议 `<slot>.<版本族>`，如 `bubble.8200`） |
| `status` | `verified` / `experimental` / `deprecated` |
| `priority` | 越大越先试；同槽位内 `verified` 的区间不允许重叠（lint 管） |
| `match` | 版本条件：`fp`（12 位数组，精确）/ `versionCodeMin` / `versionCodeMax` / `versionNameRegex`；缺省 = 任意版本（generic 规则用） |
| `anchors` | 锚点数组；**全部命中**才算命中（`all`），可按需用 `anyOf` 分组 |
| `verify` | 可选的运行时自检名（如「取到的 Adapter 能解析出至少 1 个气泡子 View」） |
| `action` | 执行器里的动作名（枚举，代码内实现；规则文件不能写任意代码） |

**锚点类型（`kind`）与涉及现有实现的例子**

| kind | 含义 | 现有代码里的例子 | 离线可扫？ |
|---|---|---|---|
| `classSuffix` | 类名后缀（不写全限定名） | `ChatFooter`（`HomeListCardFeature.kt:640`）、`LauncherUIBottomTabView`（`:1727`）、`ChattingContent`（`FloatingChatFooterController.kt:1211`）、`ChattingUILayout`（`FloatingChatTopBarController.kt:2171`）、`ActionBarContainer`（`:2180`） | 可 |
| `methodSignature` | 类 + 方法名/参数/返回（DexKit 缓存里存的 descriptor） | `ChattingDataAdapterV3` 绑定方法（`MessageBubbleFeature.kt:148` 的 `locateAdapterBindMethod`） | 可 |
| `stringLiteral` | 精确字符串锚点（`usingEqStrings` 习惯） | 项目里大量使用（`docs/FEATURE_FRAMEWORK.md` 各处） | 可 |
| `resourceName` | 宿主资源名 → 运行期 `getIdentifier(name, "id", "com.tencent.mm")` | 气泡 `bkl` / `bkg` / `kpw` / `brp` / `brl` / `bro` / `bs0` / `bs2`（`MessageBubbleFeature.kt:1462-1498`） | 可（资源表） |
| `viewStructure` | 视图层级形状（结构化查找，不依赖 id） | 顶栏「标题容器」（`FloatingChatTopBarController.kt:1727` 起的结构查找）；底栏「`ChatFooter` 下的 `ChattingContent`」 | **离线不可 → `needsDevice`** |
| `resourceId` | 写死 id（不推荐） | 「`0x7f090123` / `0x7f0a013b`」只出现在注释里（`:1727-1728`） | 可，但**禁止**当主锚点 |

**解析（运行时）**

```text
resolve(slot, host):
    for rule in slot.rules.sortedByDescending(priority):
        if not match(rule.match, host): continue          # fp / versionCode / regex
        if all(probe(anchor, host) for anchor in rule.anchors):
            if rule.verify == null or selfcheck(rule.verify, host):
                return rule
    return null                                            # → 未命中（§4.5 策略）
```

**命中报告 `HitReport`（一次扫描的产物）**

```json
{
  "schemaVersion": 1,
  "generatedAt": "2026-12-25T11:30:00+08:00",
  "where": "device",
  "host": {
    "versionName": "8.0.76", "versionCode": 3140,
    "clientVersion": "", "tinkerId": "", "patchId": "",
    "fp": "000000000000", "apkSha256": "…"
  },
  "summary": { "hit": 11, "miss": 1, "skipped": 1, "needsDevice": 0 },
  "slots": [
    { "slot": "chat.bubble", "status": "hit", "rule": "bubble.family.49-81", "ruleStatus": "verified", "ms": 12 },
    { "slot": "home.bottomBar", "status": "miss", "tried": [
        { "rule": "bottomBar.family", "failed": ["classSuffix:LauncherUIBottomTabView"] }
    ]},
    { "slot": "chat.quickToolbar", "status": "skipped", "reason": "feature_disabled" }
  ]
}
```

`status` 取值：`hit`（命中）、`miss`（全部候选失败）、`skipped`（功能未启用 / 不适用）、`needsDevice`（离线扫不了结构锚点）、`error`（扫描器异常）。

### 4.2 升级适配 7 步（总表）

| # | 步骤 | 输入 | 输出 | 可自动化部分 | 必须人工确认 |
|---|---|---|---|---|---|
| 1 | 新版本安装包获取 | 官方/可信渠道的 APK、版本号 | APK + `8.0.xx.meta.json`（versionName/versionCode/clientVersion/tinkerId/patchId/sha256/签名/ABI） | 元数据提取、sha256、签名校验、ABI 检查、写 meta.json | 是否正版渠道、签名是否一致、ABI 是否含 arm64-v8a（本分支仅 arm64，`AGENTS.md`）、versionCode 是否大于上一已验证 |
| 2 | 自动化扫描定位 | APK（或设备上的微信进程）+ `beauty-slots.v1.json` | 命中报告 `8.0.xx.json` | 全部 13 槽位 × 候选规则探测、生成 HitReport 与摘要 | 无（只处理工具报错） |
| 3 | 看未命中报告 | 命中报告 + 上一版报告 | 未命中清单 + 每条结论（锚点变 / 区间缺 / 真失效 / 需设备） | diff 两份报告、按状态分组、生成 Markdown 摘要 | 逐条给出结论并留记录（填写「处理决定」） |
| 4 | 只补未命中的映射规则，旧版规则保留 | 步骤 3 的结论、新版本的反编译证据（DexClub/JADX） | `beauty-slots.v1.json` 的 diff（新增候选规则/扩区间/调 priority）+ 重扫全绿的报告 | 规则 lint（schema、区间重叠、必填字段）、重跑扫描器、生成 diff | 每条新规则写「为什么补、旧规则为什么不删」；决定 `status` 是 `experimental` 还是 `verified`（后者要等第 5 步） |
| 5 | 旧版与新版各跑最小回归清单 | 上一已验证版本 + 新版本；真机；§4.4 清单 | 逐槽位 pass/fail + 截图 + 失败槽位列表 | 可自动项（清单里标「自动」的：扫描、日志、截图归档）；其余靠手点 | 全部「人工」列项；失败槽位回步骤 4 或走回退（§4.5） |
| 6 | 更新「已验证版本」表 | 回归结果 | 支持表（docs 的 `BEAUTY_VERSION_SUPPORT.md`）+ `profiles` 更新 + 规则升 `verified` | 从 `profiles` 生成 Markdown 表、lint 校验表 ↔ 规则一致 | 确认日期、备注、验证人；未验证的写 `known`（参考 `docs/FEATURE_FRAMEWORK.md:220` 对 8.0.78 的写法） |
| 7 | 发布 | 全部通过的报告 + 支持表 | 模块发版（release notes 写「适配微信 8.0.xx（versionCode）」；规则随 assets 发） | CI：`hchat_adapt_lint` + JSON Schema + 支持表一致性检查 | 发版说明、是否把新版本列为默认支持、是否回滚 |

**触发条件（什么时候走 SOP）**

| 变化 | 例子 | 处理 |
|---|---|---|
| 新小版本 / 大版本 | 8.0.81 → 8.0.82 | 全流程 1–7 |
| Tinker 热更（versionCode 不变、`clientVersion/tinkerId/patchId` 变） | 客户端热修 | 走 1（只取指纹）→ 2 → 3；`fp` 不在 profiles → 按 `unknown`；若只跑「适配体检」确认命中即可把 fp 加进同一 profile 的「已验证指纹」 |
| 只发主题包 / 规则文件（不发版） | `beauty-slots` 规则更新 | 只需 3、4、lint，不需 1、5（除非改动作） |

### 4.3 分步说明

#### 步骤 1 · 新版本安装包获取

- **输入**：新版本 APK（本机环境变量沿用项目约定 `WECHAT_APK_8049` / `WECHAT_APK_8066` …，`docs/AI_CODING_TUTORIAL.md:640`）。
- **输出**：本地 APK + `reports/adaptation/8.0.xx.meta.json`。
- **自动化**：

```sh
export WECHAT_APK_8082="/你的路径/微信8082.apk"
python tools/hchat_adapt_scan.py --meta-only "$WECHAT_APK_8082" \
    --out reports/adaptation/8.0.82.meta.json
# 内部：aapt2 dump badging（versionName/versionCode/ABI）→ sha256sum → apksigner verify → 写 JSON
```

- **必须人工确认**：签名证书与上一版本一致（不一致直接停）；渠道可信；`versionCode` 大于上一已验证版本（若相同而 `clientVersion/tinkerId` 变了 → 是热更，走热更分支）；APP 是否仍为 `com.tencent.mm` 的正式包。

#### 步骤 2 · 自动化扫描定位

- **输入**：APK + `beauty-slots.v1.json` +（可选）上一版本报告。
- **输出**：`reports/adaptation/8.0.xx.json`（`HitReport`）。
- **自动化**：全部 13 个槽位按 priority 依次试候选规则；离线模式探「类 / 方法 / 字符串 / 资源」四类锚点，`viewStructure` 类锚点标 `needsDevice`；设备内模式（模块「适配体检」页）跑全套。
- **必须人工确认**：无。只在 scanner 自身报 `error` 时停。

#### 步骤 3 · 看未命中报告

- **输入**：新报告 + 上一版报告。
- **输出**：未命中清单 + 每条结论。
- **自动化**：`hchat_adapt_diff.py` 输出「新增未命中 / 区间未覆盖 / 命中规则改变 / 需设备复测」四类。
- **必须人工确认**：逐条给结论（下表），结果写入报告旁的 `decisions` 字段或 PR 描述。

| 报告状态 | 含义 | 默认处理 |
|---|---|---|
| `hit` 且 `ruleStatus = verified` | 旧规则新版本仍命中 | 无需动作 |
| `hit` 且 `ruleStatus = experimental` | 命中但规则未验证 | 设备验证通过后升 `verified` |
| `miss` → 只有 `versionCode` 区间没覆盖，但锚点其实命中 | `range-gap` | 扩区间 / 加一条覆盖新区间的新规则（旧规则不动） |
| `miss` → 锚点全失败 | `anchor-changed` | 用新版本反编译证据写**新**候选规则（旧规则保留） |
| `miss` → 多个候选都只命中一半 / 多锚点同时命中 | `ambiguous` | 人工挑更稳的锚点（结构优先于写死 id） |
| `needsDevice` | 离线扫不出 `viewStructure` | 上设备用「适配体检」复测 |
| `error` | 扫描器异常 | 先修工具，不贸然改规则 |

#### 步骤 4 · 只补未命中的映射规则（旧版规则保留）

- **输入**：步骤 3 的结论；新版本的反编译证据（DexClub / JADX，按 `AGENTS.md` 要求「不确定先用 DexClub 确认，不能猜混淆名」）。
- **输出**：`beauty-slots.v1.json` diff + 重扫报告。
- **自动化**：规则 lint（见下）；重跑 `hchat_adapt_scan.py` 确认「未命中 = 0」且「旧版报告不变」。
- **必须人工确认**：
  - 新增规则必须写清「为什么补、锚点依据是什么」（引用反编译证据）。
  - **旧规则处理红线**：`verified` 旧规则**不删、不改锚点**，只能追加新规则或调 `priority`；只有确认「该类在新版已彻底移除」才能把旧规则标 `status: "deprecated"`（保留 ≥ 2 个版本，不物理删除）。
  - `match` 区间与旧规则重叠时由 `priority` 解决；两条同 priority 的 `verified` 规则区间不得重叠（lint 报错）。
- **规则 lint 规则清单**：schema 合法；`id` 唯一；`status` 合法；`priority` 不冲突；同槽位 `verified` 区间不重叠；每条 `experimental/verified` 规则必须有 `anchors` 且至少一条非 `resourceId`；`deprecated` 规则必须带 `deprecatedAt` 与 `note`；规则里不得出现全限定类名（只允许后缀）与写死资源 id。

#### 步骤 5 · 旧版 + 新版各跑最小回归清单

- **输入**：上一已验证版本（例：`8.0.81`，见 §4 开头的注释证据）与新版本；至少一台 arm64 真机；§4.4 清单。
- **输出**：每个槽位的 `pass / fail` + 1 张截图 + 失败清单。
- **自动化**：设备内「适配体检」→ 生成 HitReport；`logcat`/`HLog` 关键字抓取（`[Hchat:` 前缀）；截图归档；失败槽位自动标红。
- **必须人工确认**：§4.4 里的全部「人工」列（界面观感、点击/长按/输入、滚动流畅度）。**截图只作为证据留存，不需要逐像素比对**。

#### 步骤 6 · 更新「已验证版本」表

- **输入**：回归结果。
- **输出**：`docs/BEAUTY_VERSION_SUPPORT.md` 的表格（§4.7 模板）+ `beauty-slots.v1.json` 的 `profiles`。
- **自动化**：由 `profiles` 生成 Markdown 表；`hchat_adapt_lint.py` 校验「表里每个 `verified` 版本都有 profile」「profile 里的 `hitSlots` 与最近报告一致」「`verified` 规则覆盖该 `versionCode`」。
- **必须人工确认**：验证日期、备注、验证人；**没跑清单 5 就只能写 `known`（已登记未验证）**，不能写 `verified`。

#### 步骤 7 · 发布

- **输入**：全部通过的报告 + 支持表。
- **输出**：模块发版（release notes 写「适配微信 8.0.xx（versionCode）」；规则随 `assets/adaptation/` 发）。
- **自动化**：CI 跑 `hchat_adapt_lint.py` + JSON Schema 校验 + 支持表一致性；生成变更日志。
- **必须人工确认**：release notes、是否把新版本设为「默认支持」、回滚预案（上一版规则文件随旧版模块保留）。

### 4.4 最小回归清单（按适配槽位）

> 「最小」= 每个过审版本（旧 + 新）各跑一遍本表 13 行；每行勾选「通过 / 失败 / 不适用」。可自动列写「自动」的由「适配体检」+ 日志抓取完成；其余为人工。

| # | 槽位 | 触发路径（各 1 次） | 通过标准 | 自动？ | 失效回退 |
|---|---|---|---|---|---|
| 0 | 冒烟（前置） | 冷启动微信 → 打开模块设置页 → 切一次主题 → 关闭全部美化开关 → 再进会话 | 不崩、不卡首屏；设置页可开；主题切换即时；关闭后观感回原生 | 半自动（扫描 + 日志） | — |
| 1 | `chat.bubble` | 单聊：左/右文本各 1、图片 1、红包 1、转账 1、系统消息 1；深色再来一遍；连发 5 条 | 气泡底/圆角/玻璃符合当前主题；连续气泡不串位；引用块和红包内容不被裁 | 人工（截图） | 原生气泡背景 |
| 2 | `chat.bubble.text` | 打开「消息文本颜色」，浅/深 × 左/右 四档 | 文字颜色生效；关闭后回微信默认 | 人工 | 微信默认字色 |
| 3 | `chat.time` | 会话列表/聊天内时间：4 种模式循环 + 自定义格式串 | 文本格式/隐藏正确 | 人工 | 微信默认时间 |
| 4 | `chat.inputHint` | 输入框提示开关切换；重启会话 | 占位文案出现/消失正确 | 人工 | 微信原生 hint |
| 5 | `chat.footer` | 打开单聊看输入栏；弹键盘、表情面板、语音；长按输入框；退出重进 | 胶囊底/圆角/边距正常；输入与点击不丢；键盘弹起不遮挡 | 人工（截图） | `ChatFooterChromeCoordinator.clearFooter` 等还原到原生 |
| 6 | `chat.footer.menu` | 长按一条消息 → 菜单；点「复制」等菜单项 | 菜单玻璃生效、位置正常；菜单项点击正常 | 人工 | 原生弹层 |
| 7 | `chat.topbar` | 单聊 + 群聊：看顶栏胶囊；点返回/三点；长群名 | 胶囊/分离/合并正常；标题不截断不跑偏；返回和菜单可点 | 人工（截图） | 原生 ActionBar |
| 8 | `chat.quickToolbar` | 会话页触发快捷工具栏；逐个按钮点一次；滑动列表 | 工具条位置/玻璃正常；按钮动作能触发；不与列表滑动冲突 | 人工 | 不显示覆盖层 |
| 9 | `home.list` | 主界面列表：滚动、长按行、进「我的资料/个人资料」 | 行卡圆角/底色/分割线正常；滚动不卡；点击进会话正常 | 人工（截图） | 原生行背景 |
| 10 | `home.topMenu` | 主界面右上角「+」菜单 | 菜单玻璃生效；菜单项可点 | 人工 | 原生菜单 |
| 11 | `home.text` | 首页标题/副标题颜色开/关；深色模式 | 颜色生效，深色下可读 | 人工 | 微信默认字色 |
| 12 | `home.bottomBar` | 四个 tab 依次点；看角标；切到自定义底栏/悬浮底栏再关闭 | 底栏/悬浮胶囊正常；切换 tab 正常；关掉后回微信原生底栏 | 人工（截图） | 恢复原生 `LauncherUIBottomTabView` 子项可见性 |
| 13 | `chat.avatar` | 隐藏头像（自己/对方）、圆角头像（拖到 50%）、自定义头像（换 1 个联系人） | 显隐/圆角/替换正确；列表与聊天页一致 | 人工 | 原头像 |

**性能项（每版本至少 1 次，记录即可）**：聊天列表快速滚动 15 s、首页列表滚动 15 s，帧率不低于上一已验证版本的 ±5%（`dumpsys gfxinfo com.tencent.mm` 或现有调试手段，**待确认**用哪个指标）。

### 4.5 失效影响面控制

**1）单个槽位失效只回退该槽位到原生样式**

- 每个槽位的 apply / revert 各自独立，`try-catch` 到边界（不让异常冒到微信主线程）。
- apply 前保存「前置快照」（原 background / padding / visibility / layoutParams / 被改过的子 View 列表），失败或关闭时用现有还原入口换回：
  - 气泡：`restoreBoundBubble`（`MessageBubbleFeature.kt` 内，绑定前先还原上一次的状态）。
  - 底栏/菜单：`ChatFooterChromeCoordinator.clearFooter`（`FloatingChatFooterController.kt:580` 调用）。
  - 顶栏/列表卡/工具条：各 controller 现有的 `clear*` / `restore*` 逻辑（迁移时把「还原」写成每槽位必须实现的 `revert(slot)`）。
- 一个槽位失败**不得**影响另一个槽位：槽位之间不共享可变状态（现在 controller 之间已有各自实例，保持）。

**2）连续异常 → 自动禁用（槽位级）**

- `SlotGuard` 为每个 `(fp, slotId)` 记 `failCount`；同一进程内 **≥ 2 次**失败 → 该槽位本进程内不再 apply（`slot.disabled(fp, slotId)`），写一条 `HLog.e`，在命中报告里标 `disabledByFailure`。
- 下次冷启动计数清零（可能是偶发时机问题）；若同一 fp 连续 3 个进程都自禁用 → 写进 `profiles[fp].status = "blocked"`，等待人工排查。

**3）安全模式（全局）**

| 触发条件 | 动作 |
|---|---|
| 连续 3 个以上不同槽位在 5 分钟内失败 | 进入安全模式 |
| 上次进程停在「美化 apply 阶段」（启动时发现 `pending_apply` 标记未清） | 视为 crash loop → 进入安全模式 |
| 用户在「适配体检」页手动点「禁用 B 端美化」 | 进入安全模式 |

- 安全模式 = **B 端所有美化执行器不接管**（回原生）；**A 端设置页、主题切换、预览仍可用**。
- 写入 `Hchat_theme_config`：`safe_mode = true`、`safe_reason`、`safe_at`；美化分组页顶部给横幅 + 「退出安全模式」按钮；退出后清标记。
- 进入安全模式时把触发时的最近命中报告保留（`reports/adaptation/<fp>-safe.json`），方便事后定位。

**4）未验证版本上的默认策略**

| 版本状态 | 判定条件 | B 端默认 | A 端 |
|---|---|---|---|
| `verified` | `profiles` 有 `fp` 且 `status=verified`（跑过 §4.4） | 全部 `verified` 规则可用；失败按 1）/ 2）回退 | 正常 |
| `known`（已登记未验证） | 支持表有 `versionCode` 但未跑清单（例：docs 里 8.0.78 的写法，`docs/FEATURE_FRAMEWORK.md:220`） | 只允许 `experimental` 的 structural 候选；**1 次失败即禁该槽位**；顶部提示「当前微信版本未验证」 | 正常 |
| `unknown` | 不在支持表且无 `fp` 命中 | **默认不接管 B 端**（等同安全模式）；提供「临时试用」开关（仅本次进程有效，冷启动重置） | 正常（主题设置/预览可用） |

- 热更指纹变化（`versionCode` 没变但 `fp` 变）→ 视同 `unknown`（除非该 `fp` 已在 `profiles`）；提示「检测到微信热更新指纹变化，请重跑适配体检」。
- 文案统一：设置页「美化」分组顶部的提示条，不弹窗打断。

### 4.6 扫描 / 核对脚本（命令行形式 + 伪代码）

**命令行形式（建议放 `tools/`，随仓库脚本文化一致：`scripts/` 下已有大量 `run_*_tests.cjs`）**

```sh
# ① 只读元数据（步骤 1）
python tools/hchat_adapt_scan.py --meta-only "$WECHAT_APK_8082" \
    --out reports/adaptation/8.0.82.meta.json

# ② 离线扫描（步骤 2）：类/方法/字符串/资源；结构锚点标 needsDevice
python tools/hchat_adapt_scan.py --apk "$WECHAT_APK_8082" \
    --rules app/src/main/assets/adaptation/beauty-slots.v1.json \
    --baseline reports/adaptation/8.0.81.json \
    --out reports/adaptation/8.0.82.json

# ③ 报告 diff（步骤 3）
python tools/hchat_adapt_diff.py \
    --old reports/adaptation/8.0.81.json \
    --new reports/adaptation/8.0.82.json \
    --markdown reports/adaptation/8.0.82.undecided.md

# ④ 设备内复测（步骤 2/5 的 needsDevice）：模块「适配体检」页 → 导出 JSON
#    设备端路径示意（待确认）：/sdcard/Android/data/com.tencent.mm/files/Hchat/adaptation/<verCode>-<fp>.json
adb pull /sdcard/Android/data/com.tencent.mm/files/Hchat/adaptation/3140-000000000000.json \
    reports/adaptation/8.0.76.device.json

# ⑤ 规则 + 支持表 lint（CI）
python tools/hchat_adapt_lint.py \
    --rules app/src/main/assets/adaptation/beauty-slots.v1.json \
    --profiles reports/adaptation/profiles.json \
    --support-doc docs/BEAUTY_VERSION_SUPPORT.md
```

**离线扫描伪代码（`hchat_adapt_scan.py`）**

```text
def scan(apk, rules, baseline):
    host = read_host_meta(apk)            # aapt2 badging + apksigner + sha256
    host.fp = sha1(f"{versionName}|{versionCode}|{clientVersion}|{tinkerId}|{patchId}")[:12]

    report = HitReport(host=host, generatedAt=now(), where="offline")
    for slot in rules.slots:
        result = SlotResult(slot=slot.id)
        for rule in sorted(slot.rules, key=lambda r: r.priority, reverse=True):
            if not match(rule.match, host):
                result.add_tried(rule, "version_mismatch")
                continue
            probes = []
            for a in rule.anchors:
                if a.kind == "viewStructure":
                    probes.append(Probe(a, status="needsDevice"))
                else:
                    probes.append(probe_offline(apk, a))     # 类/方法/字符串/资源表
            if all(p.ok for p in probes):
                result.hit = rule.id
                result.rule_status = rule.status
                break
            result.add_tried(rule, [p.fail_reason for p in probes if not p.ok])
        if result.hit is None:
            result.status = "needsDevice" if any_needs_device(result) else "miss"
        report.slots.append(result)

    report.summary = summarize(report.slots)
    if baseline: report.diff = diff(baseline, report)     # 新增未命中/区间缺/规则变化
    return report
```

**设备内探测（同一套规则语义，实现换成运行时 API）**

```text
def probe_device(anchor, host):
    classSuffix   -> host.classLoader 里枚举/已知缓存类名 endsWith(value)
    methodSignature -> Dexter/反射：类 + 方法名 + 参数个数/类型
    stringLiteral -> 扫描宿主 dex 字符串（或复用 DexKit 的 usingEqStrings）
    resourceName  -> host.resources.getIdentifier(value, "id", "com.tencent.mm") != 0
    viewStructure -> 在目标 Activity 的 decorView 上结构化查找（现有控制器的查找函数）
```

**核对脚本（`hchat_adapt_lint.py`）检查项**

1. `beauty-slots.v1.json` 过 schema；`slots` 覆盖 §4.4 的 13 个 id（不能少、不能多）。
2. 每条 `verified` 规则：`match` 至少限定 `fp` 或 `versionCode` 区间；同槽位 `verified` 区间不重叠。
3. `profiles[].fp` 与 `versionCode/versionName` 对应的报告存在且 `summary.miss == 0`。
4. 支持表里 `verified` 行 ⇔ `profiles.status == verified`（双向一致）。
5. 支持表里每行 `versionCode` 升序；`verifiedAt` 不晚于今天。
6. 无 `resourceId` 作为唯一锚点；无全限定类名（规则只写后缀）。

### 4.7 版本支持表模板

**Markdown（放 `docs/BEAUTY_VERSION_SUPPORT.md`，每个版本一行）**

| 微信版本 | versionCode | 指纹（fp12） | 命中槽位 | 状态 | 验证日期 | 备注 |
|---|---|---|---|---|---|---|
| 8.0.49 | 2600 | `<fp12>` | 13/13 | verified | 2026-XX-XX | 底栏/顶栏注释标注 verified（`FloatingChatFooterController.kt:123`） |
| 8.0.76 | 3140 | `<fp12>` | 13/13 | verified | 2026-XX-XX | versionCode 见 `AI_CODING_TUTORIAL.md:633` |
| 8.0.78 | `<待确认>` | `<待确认>` | — | known | — | 仅登记未验证（`FEATURE_FRAMEWORK.md:220`） |
| 8.0.82 | `<新>` | `<fp12>` | 12/13 | known | — | 1 个槽位未命中，待补规则 |

> 上表是**模板示例**：`versionCode` 列已按真实对照表填好（8.0.49=2600、8.0.76=3140），`<fp12>`、命中数与日期为占位，由扫描/回归填写。

状态词：`verified`（跑过 §4.4 清单）/ `known`（已登记未验证）/ `blocked`（连续失败被禁）/ `deprecated`（不再支持）。

**机器可读（`profiles` 片段）**

```json
{
  "profiles": [
    { "versionCode": 2600, "versionName": "8.0.49", "fp": "…", "status": "verified",
      "verifiedAt": "2026-12-20", "hitSlots": "13/13", "note": "footer/topbar 注释证据" },
    { "versionCode": 3140, "versionName": "8.0.76", "fp": "…", "status": "verified",
      "verifiedAt": "2026-12-20", "hitSlots": "13/13", "note": "" },
    { "versionCode": 3260, "versionName": "8.0.82", "fp": "…", "status": "known",
      "verifiedAt": "", "hitSlots": "12/13", "note": "home.bottomBar 未命中，待补规则" }
  ]
}
```

**「已验证版本」的记录纪律**（沿用仓库既有约定）

- 只在真机跑完 §4.4 后才写 `verified`；「登记」与「已验证」分开（参考 `docs/FEATURE_FRAMEWORK.md:220` 对 8.0.78 的写法）。
- 没有 APK / 没有设备 → 写 `known` + 备注「未验证」，不把已确认的版本记录自动扩展到新版本。
- 每个 `verified` 版本必须能追到一份 HitReport（`reports/adaptation/<versionName>.json`）。

---

## 5. 实施路线与取舍

### 5.1 分期路线（4 期，每期可独立验收）

> 人日为粗估（±30%）；§3.4 已有分项。每期的「验收标准」都是可在真机/单测里验证的断言。

#### P1 · 骨架：token 注册表 + 主题 Schema + 默认值（不改界面观感）

- **范围**：`HchatTokenRegistry`（44 token + 默认值 + 18 组件 / 5 场景枚举）；`HchatThemePack / Parser / Validator / Resolver`；`HchatThemeLegacyMap` + 迁移器；`HchatMiuixTheme` 改读 `LocalHchatTheme`（只接基础色板）。
- **涉及文件**：新建 `ui/theme/*`（5 个文件）；改 `UI/MiuixSettingsPage.kt:2899`（`HchatMiuixTheme`）、`:1230-1234`（注入点）；新增单测。
- **验收标准**：
  1. `HchatThemeValidator` 对 `Cover-Light.hctheme.json` / `Cover-Dark.hctheme.json` 返回 `ok = true`、`fatal = []`（本稿的 Python 校验器就是它的原型，附录 D）。
  2. 未选主题时 `ResolvedTheme` 的 44 个 token 与 `HchatTokenRegistry` 默认逐项相等（快照单测）；`HchatTokenRegistry` 默认与 7 个 `*Settings` 的 `DEFAULT_*`（及 `refraction` 的逐组件默认）逐项相等（白名单比对单测）。
  3. `HchatMiuixTheme` 产出的主色在浅色 = `#5E80F1`、深色 = `#90A8F8`；系统深浅切换后自动变。
  4. 老用户升级：B 端 3 处（气泡 / 悬浮底栏 / 列表卡）截图对照与升级前一致。
  5. 迁移器只读老键：单测断言迁移前后 legacy prefs 的所有键值不变。
- **估算**：7.5 人日。

#### P2 · 加载与注入：Repository + Store + 主题设置页 + 公共控件

- **范围**：`HchatThemeRepository`（内置 assets）；`HchatThemeStore` + `LocalHchatTheme`；主题设置页（列表/详情/切换/恢复跟随/校验报告）；`SettingsCard` / `SwitchRow` / `InputRow` / `ColorPickerRow` / `PopupChoiceRow` / `ActionRow` / `BottomActionBar` / `InsetDivider` 8 个公共控件接 token；4 套滑杆 + 2 处手写 → `GlassStyleSection`；`practicalFeatureGroups` 加「主题」入口；`HchatConfigBackup.prefsNames` 补缺失 prefs。
- **涉及文件**：`UI/MiuixSettingsPagePages.kt`（8 个控件）、`UI/MiuixSettingsPage.kt`（入口 + 备份）、`UI/HomeGlassMiuixPages.kt:875`、`UI/FloatingChatFooterMiuixPage.kt:445`、`UI/FloatingChatTopBarMiuixPage.kt:260`、`UI/QuickToolbarMiuixPage.kt:379`、`UI/CustomBottomBarMiuixPage.kt:401/461`、`UI/MiuixSettingsPageSections.kt:2788`。
- **验收标准**：
  1. 主题页切换 `Cover Light ↔ Cover Dark`：设置页公共控件在 1 帧内变化，无需重启；日志打点的切换耗时 P95 < 50 ms。
  2. 把 `radiusCard` 改成 30，`SettingsCard` 圆角随之变化（截图 1 张）。
  3. 导入非法文件（非 JSON / 类型错 / `schemaVersion=2`）被拒并列出 fatal；导入 `cover.light` 后出现在列表且可应用。
  4. `GlassStyleSection` 替换顶栏页后，滑杆范围/默认值与旧页逐项一致（对比表）；全仓 `GlassSliderRow` / `FloatingFooterSliderRow` / `FloatingTopBarSliderRow` / `QuickToolbarSliderRow` 的引用变为 0。
  5. 配置备份回归：导出 → 清数据 → 导入，主题选择 + 6 个玻璃 prefs 全部恢复。
  6. 老用户自定义项显示「已自定义」；点「恢复跟随主题」后落回主题值。
- **估算**：11.0 人日。

#### P3 · 内置主题 + B 端接入 + 版本适配模型

- **范围**：内置 `Cover-Light` / `Cover-Dark`（assets + index）；15 个美化页迁出 `ui/beauty/` 并拆子页（v3 §5.1 的 5–8 条）；`LiquidGlassCardDrawable` / `ChatLiquidGlassSurface` / `MessageBubbleFeature` 等 6 组执行器接 token；气泡左右底色 + 尾角；`beauty-slots.v1.json` + `HitReport` + 「适配体检」页 + `SlotGuard` / 安全模式。
- **涉及文件**：§3.3 的 B 端表；`UI/MiuixSettingsPageSections.kt` 的 6 个页面段；`assets/themes/*`、`assets/adaptation/beauty-slots.v1.json`。
- **验收标准**：
  1. 新装默认主题（哪套由产品定）在浅/深下与 `Cover-Light` / `Cover-Dark` 各 1 张对照截图一致；`pendingCalibration` 项的差值在允许范围（列出差异）。
  2. 15 个美化页全部可用，保存/生效路径不回退（v3 的即时生效）；4 套滑杆实现已删除，页面只剩 `GlassStyleSection(componentId=…)`。
  3. 在 ≥2 个已支持版本（8.0.49 / 8.0.76 / 8.0.81）上，13 槽位命中 ≥ 12/13；未命中槽位原生回退、无崩溃。
  4. 「适配体检」页能生成 `HitReport` 并落盘；把一个 `profiles` 里没有的 fp 喂进去 → B 端默认不接管（按 `unknown` 策略）。
  5. 故障注入：让某槽位 apply 抛异常 → 只有该槽位回退；连续 3 个槽位失败 → 进安全模式并出现横幅。
  6. 聊天/首页列表滚动帧率不低于基线 ±5%（记录一次 gfxinfo）。
- **估算**：18.0 人日。

#### P4 · 外部主题包：导入 / 在线更新 / 可视化编辑

- **范围**：SAF 导入/导出/删除 + 冲突处理；在线索引与更新（sha256 校验）；可视化编辑器（token 表单 + 实时预览，复用 P2 的 `BeautyPreviewCard` 扩展）；分享。
- **验收标准**：
  1. 导入合法包可应用；非法包（超 256 KB、类型错、`schemaVersion=2`、`extends` 缺失）均被拒并显示原因。
  2. 同 `id` 不同 `version`：高版本覆盖并备份旧包；低版本拒绝。
  3. 在线更新：下载 → sha256 不匹配则拒绝；断网只影响「检查更新」。
  4. 编辑器改任一 token → 预览即时变化；导出的 `.hctheme.json` 能再次通过 Validator，且**不带任何宿主类名 / 资源 id**（断言测试）。
  5. 导入/导出的主题包大小 ≤ 256 KB，读取耗时 < 100 ms。
- **估算**：7.5 人日。

**裁剪线（如果人力不足）**：最低可交付 = **P1 + P2 的 A 端部分**（主题可选可切换 + 公共控件 token 化）；P3 是本需求「B 端真正变样 + 可维护的版本适配」的核心，不能砍；P4 可延后。

### 5.2 能力边界：哪些参数适合外置，哪些必须留在代码里

| 能力 | 外置到主题包？ | 理由 |
|---|---|---|
| 颜色（含气泡左右底色、文字色） | ✅ L1/L2/L3 | 纯值，无语义风险 |
| 圆角（气泡/卡片/控件/输入/菜单/胶囊） | ✅ | 纯值；尾角是新增能力，0 = 现状 |
| 玻璃强度：`blurLevel` / `glassAlpha` / `refractionLevel` / `dispersion` / `glassStrokeWidth` / `glassHighlight` / `glassShadow` | ✅ | 与现有 `LiquidGlassCardStyle` / `ChatLiquidGlassParams` 字段一一对应；范围由注册表与设备档位钳制 |
| 描边、字号、组件内排版间距（卡片内边距/页面边距/行高/分割线缩进） | ✅ | 局部排版值，不改变结构 |
| 组件级 / 场景级覆盖 | ✅（限 18 / 5 个固定 id） | 「按部位换风格」的需求 |
| 位置 / 尺寸类参数（`bottom_margin`、`top_margin`、`side_margin`、`bar_height`、`icon_size`、`input_padding_*`） | ❌ v1 | 影响布局与点按区域；放回去会让「主题」变成「布局修改」，也容易与微信手势冲突（v3 的取舍）。仍由功能页/legacy prefs 管 |
| 图片 / 图标资源（气泡 14 槽位、底栏图标、自定义头像） | ❌ v1 | 属「素材」，已有 `MessageBubbleStore` / `CustomBottomBarIconStore`；主题包只存文本，避免打包资源与版权/审核问题（**待确认** 是否要 v2 支持 assetRef） |
| 功能开关（`enable`）与交互（点击、长按、手势） | ❌ | 主题不应改变行为；v3 已定「B 端不加手势」 |
| Hook / 锚点 / 版本规则 | ❌（独立文件，不进主题包） | 属适配层（§4）；与主题正交；避免「换个主题改变 Hook 目标」 |
| 动画时长 / 曲线 / 转场 | ❌ v1 | 现有 90/210ms tween 等；v3 明确不新增动画，避免与微信滚动冲突 |
| 字体族 / 字体文件 | ❌ v1 | 只外置字号；字体文件会带来体积与加载成本 |
| 模糊 / 折射算法、3-pass 参数、AGSL shader | ❌ | 性能与稳定性核心，留代码 |

**边界判断标准（新参数要不要进主题包）**：① 它是不是「值」而不是「结构/行为」？② 它会不会影响触摸或布局路径？③ 它是否需要新资源文件？三条都「否/值」才可进主题包；否则留代码。

### 5.3 性能：模糊 / 玻璃在低端机的降级策略

**现状基线（本次核对）**

- `LiquidGlassCardDrawable`：3-pass 可分离高斯模糊、0.25x 缩放 + API 33+ AGSL 折射/色散（类注释 `LiquidGlassCardDrawable.kt:47-56`）。
- `ChatLiquidGlassSurface`：`BACKDROP_CAPTURE_SCALE = 0.25f`（`:123`），滚动节流 56ms / 120ms（`:124-125`）。
- 入口门槛：`isLiquidGlassSupported()` = `Build.VERSION.SDK_INT >= 33`（`UI/MiuixSettingsPage.kt:612`）；`minSdk = 27`（`app/build.gradle.kts:18`）。
- 现状默认值本来就很克制：`blur = 6`、`alpha = 24`、`dispersion = false`；主题默认值延续（§2.3.3）。

**设备档位（`HchatDeviceTier`，运行时二次钳制，优先级高于主题包）**

| 档位 | 判定 | `blurLevel` | `refractionLevel` | `dispersion` | `glassAlpha` | `glassHighlight` | 说明 |
|---|---|---|---|---|---|---|---|
| HIGH | `SDK >= 33` 且非低内存机 | 原值（注册表内） | 原值 | 原值 | 原值 | 原值 | 全量效果 |
| MID | `SDK < 33`，或 `ActivityManager.isLowRamDevice` 为真 | `min(原值, 6)` | `0` | `false` | `max(原值, 20)` | `min(原值, 100)` | 关折射/色散，回到半透明 + blur 上限 6（`isLiquidGlassSupported()` 的既有 fallback 方向） |
| LOW | `SDK < 33` 且低内存机 | `0` | `0` | `false` | `max(原值, 30)` | `0` | 走 `glassEnabled=false` 分支（现 `effectiveTopAlpha.coerceAtLeast(0.18f)` / `coerceAtLeast(0.14f)`，`LiquidGlassCardDrawable.kt:405-407`）；等价「纯色半透明卡」 |

- **不放大默认**：主题默认 `blurLevel 6 / glassAlpha 24` 与现状一致；主题包把 `blurLevel` 调到 40 时，HIGH 机照用、MID 机钳到 6，并在「适配体检」页显示「已按设备档位降级」。
- **校验器提前警告**：`blurLevel > 12`、`refractionLevel > 20`、`dispersion = true`、`glassAlpha < 20`、`glassHighlight > 110` → 导入报告里标「高开销」（§2.7）。
- **低端机上的 A 端**：预览卡用 `BackdropEffectScope` 小面积（v3 §4A），`GlassStyleSection` 不做整页毛玻璃。
- **测量**：调试构建里记录「`ensureShaders` 缓存命中率 / 每帧 draw 耗时 P50·P95」；发布构建不采样。回归标准：与上一已验证版本 ±5%（§4.4 性能项）。

### 5.4 维护成本与风险

**成本**

| 事项 | 频率 | 估算 | 说明 |
|---|---|---|---|
| 微信小版本升级 | 约每月 | 0.5–1.0 人日 | 扫描 + 1–3 条规则 + 清单 5 回归 |
| 微信大版本（结构改版） | 约半年 | 2–4 人日 | 多个槽位要补锚点；按清单逐槽位看 |
| 新增一个主题包 | 按需 | 0.5 人日 | 采样/取值 + 写 JSON + 跑校验 |
| 新增一个 token | 偶尔 | 0.5–1.0 人日 | 改注册表 + 消费方 + 默认保持 + 文档表 |
| 适配规则数量 | 长期 | 线性增长 | 13 槽位 × 候选规则（初始每槽位 1–2 条）；靠 `deprecated` 保留与 lint 控 |

**风险与缓解**

| 风险 | 影响 | 缓解 |
|---|---|---|
| 主题包质量参差（对比度差、乱用高开销参数） | 可读性差 / 掉帧 | 校验器对比度与高开销告警 + 设备档位钳制 + 导入页报告 |
| 语义混淆：「我调了滑杆，为什么主题一换又变了」 | 用户困惑 | 「跟随主题 / 已自定义」胶囊 + 恢复按钮；override 永远优先 |
| 老用户设置丢失 | 投诉 | 迁移器只读老键；补 `HchatConfigBackup.prefsNames`；迁移前后快照单测 |
| 3 个超大文件拆分引入回归 | 功能坏 | 先纯迁移（不改业务逻辑）+ 每步 smoke；`featureSettingsPage` 的 `featureId` 分发不变 |
| 规则区间膨胀 | 难维护 | `priority` + 区间不重叠 lint；`deprecated` 保留两版；每次升级只追加 |
| Tinker 热更绕过版本判断 | 误判「已验证」 | `fp` 含 `clientVersion / tinkerId / patchId` |
| `Miuix` 的 `Colors` 不可 `copy` | P1 卡住 | **待确认**（§6）；退路是「拿库默认再按公开字段赋值」或向库提 issue；不改变分层 |
| `squircle` / `preference` 引入未用 | 体积/依赖闲置 | 本稿仍只用已打包 AAR，不新增依赖；squircle 在 `BeautyPreviewCard` 试点（v3 建议） |
| 8.0.81 等版本未进支持表（注释说 verified） | 支持表与代码不一致 | §6-3 待确认后补表（不改代码） |

### 5.5 关键取舍一览

| 决策点 | 选了 | 没选 | 理由 |
|---|---|---|---|
| 文件格式 | JSON | YAML / TOML | 仓库已用 org.json，0 新依赖（§2.1） |
| 继承 | 单继承 `extends` | 多继承 / mixin | 不会有菱形冲突；混搭用薄子主题表达（§2.5） |
| 外观组织 | 单外观包（浅/深各选）为主，`variants` 可选 | 只做双外观包 | 配置直观；`Cover-Light` / `Cover-Dark` 可独立存在 |
| 用户自定义 vs 主题 | override 优先 | 主题优先 | 不破坏老用户习惯；可一键「恢复跟随主题」 |
| 未知 token | 忽略 + 告警 | 拒装 | 向前兼容（新包旧模块） |
| 类型错误 | 整包拒装 | 单项回落 | 不静默吞作者的错误 |
| 越界值 | 钳制 + 告警 | 拒装 | 作者意图可推断；同时不崩 |
| 单槽位失效 | 回退该槽位原生 | 整体关闭 | 影响面最小（§4.5） |
| 未验证版本 | 默认不接管 B 端（fail-closed） | 默认尝试 | 参考仓库「未验证不写入已验证」的纪律；提供手动「临时试用」 |
| 适配规则位置 | 独立 `adaptation/*.json` | 写进主题包 | 主题与 Hook 正交；主题是用户可换的，规则是维护者管的 |
| 低端机 | 运行时档位钳制 | 主题包自选开关 | 用户不必理解性能；主题选择不被设备限制 |

---

## 6. 待确认清单

| # | 待确认项 | 为什么不确定 | 影响 |
|---|---|---|---|
| 1 | 只读副本对应的 commit 是否 `43901a4a657d` | 副本无 `.git`（tarball 解压），v3 记录的值本次无法复核 | 仅影响「基线版本」的可追溯性；文件字节数与 v3 一致 |
| 2 | `top.yukonga.miuix.kmp.theme` 的 `Colors` 能否 `copy(...)` / 具名参构造 | 只读到调用 `lightColorScheme()`/`darkColorScheme()`（`UI/MiuixSettingsPage.kt:2900-2904`），未读 AAR 源码 | P1 的 `toMiuixColors()` 写法；不影响分层 |
| 3 | 8.0.81 的 `versionCode` 与它是否已属「已验证」 | 控制器注释写「verified on … 8.0.81」（`FloatingChatFooterController.kt:123`、`FloatingChatTopBarController.kt:103`、`QuickToolbarDexFinder.kt:204`），但 `docs/FEATURE_FRAMEWORK.md` 的横向清单只列到 8.0.78 | §4.7 支持表前两行的真实值 |
| 4 | `message_bubble_liquid_text_color` 与 `MessageTextColorSettings` 的 4 个颜色键要不要映射到 `bubbleInText/OutText` | 前者「空 = 不指定字色」，后者是独立功能（4 键 = 左/右 × 浅/深） | §3.7 映射表与迁移行为 |
| 5 | `contact_profile_*` 是否单列 component，还是并入 `widget.homeListCard.profile` | `HomeListCardSettings` 里有 `KEY_PROFILE_*` 与 `KEY_CONTACT_PROFILE_*` 两组键 | 组件枚举（18 个）是否要变 19 个 |
| 6 | 在线主题源是否复用 `server/plugin-market`；接口、签名/哈希、鉴权 | 仓库有该后端目录，但本次未读其接口细节 | §3.6 在线更新通道 |
| 7 | `HchatConfigBackup.prefsNames` 没有 6 个玻璃 prefs 是有意还是遗漏 | grep `UI/MiuixSettingsPage.kt:2660-2730` 区间确认未列出 | §3.7 末尾的建议（P2 补） |
| 8 | `spaceCardGap` 现状真实值 | 现有卡片间距散落在各页面 `padding` 里，未逐个读 | §2.3.3 默认值（暂取 12） |
| 9 | `FastKV` 的 `apply()` 是否异步 | `HchatStorage` 用 `FastKV.Builder`，本次未读其源码 | §3.5 的即时生效时序（最坏需要 `commit`） |
| 10 | 新装默认主题选哪套（内置默认 vs 默认 Cover Light/Dark） | 产品决策 | P3 验收的「默认主题」 |
| 11 | 深色气泡 / 输入栏 / 底部导航 / 弹层的「真值」 | Cover.png 只有 4 屏（浅色列表/会话，深色资料/播放器），无这些画面（v3 §3.4 也列为待补） | `Cover-Dark.pendingCalibration` 的 11 个派生值 |
| 12 | 设备内「适配体检」导出文件的真实路径 | 本次没有实现代码，路径为示意 | §4.6 的 `adb pull` 命令 |

---

## 附录 A 证据核对表（结论 → 文件:行）

> 只读副本：`C:/Users/Administrator/Documents/Loomy Workspace/_tmp_analysis/Hchat-alt-entry-alt-entry`（本次核对日期 2026-12-25）。行号为 `sed -n` 实读；字节数用 `ls -l`。

| # | 结论 | 证据（文件:行） | 核对方式 |
|---|---|---|---|
| 1 | 三个超大文件行数/字节 | `UI/MiuixSettingsPage.kt`（16,110 行 / 754,522 B）；`UI/MiuixSettingsPageSections.kt`（22,427 行 / 1,050,632 B）；`UI/MiuixSettingsPagePages.kt`（9,597 行 / 419,624 B） | `wc -l` + `ls -l`；与 v3 字节数一致 |
| 2 | `HchatMiuixTheme` 无 token | `UI/MiuixSettingsPage.kt:2899-2908`（`lightColorScheme()` / `darkColorScheme()` 直接传 `MiuixTheme`） | sed 读 |
| 3 | 深浅只跟系统 | `UI/MiuixSettingsPagePages.kt:9592` `isDarkMode`（`uiMode and UI_MODE_NIGHT_MASK`） | sed 读 |
| 4 | 美化分组 15 项 | `UI/MiuixSettingsPage.kt:3208` `title = "美化"`（15 个 `filterByIds`，至 `:3225`）；`practicalFeatureGroups` `:3125` | sed 读 |
| 5 | 导航与分发 | `MainSettingsPage` `:2910`；`FeatureGroupSettingsPage` `:3696`；`FeatureSettingsPage` `:4663` | sed 读 |
| 6 | A 侧美化页位置 | Sections `:1965/2444/2575/2683/2733/2821`；`MiuixSettingsPage.kt:5783`；`HomeGlassMiuixPages.kt:33/227`；`QuickToolbarMiuixPage.kt:45`；`FloatingChatFooterMiuixPage.kt:31`；`FloatingChatTopBarMiuixPage.kt:31`；`CustomBottomBarMiuixPage.kt:39/289`；`HomeTextColorMiuixPage.kt:25` | sed 读 |
| 7 | 公共控件位置 | Pages `:5205` PageScaffold、`:5279` SettingsCard、`:5292`/`:5324` SwitchRow、`:5408` InputRow、`:5435` PopupChoiceRow、`:5462` ColorPickerRow、`:6939` ActionRow、`:7408` BottomActionBar、`:7917` InsetDivider、`:9592` isDarkMode | sed 读 |
| 8 | 4 套滑杆 + 2 处手写 | `HomeGlassMiuixPages.kt:875` `GlassSliderRow`；`FloatingChatFooterMiuixPage.kt:445`；`FloatingChatTopBarMiuixPage.kt:260`；`QuickToolbarMiuixPage.kt:379`；`CustomBottomBarMiuixPage.kt:401`/`:461`；`MiuixSettingsPageSections.kt:2788` | sed 读 |
| 9 | `onValueChangeFinished` 82 处 / 7 文件 | grep `onValueChangeFinished`（ui/miuix） | grep 计数 |
| 10 | `BottomActionBar(` 182 处，纯「返回」85 处 | grep（ui/miuix） | grep 计数 |
| 11 | 玻璃/玻璃参数分布 | 「模糊」出现在 8 个设置页文件（`ConversationTabsMiuixPage`、`CustomBottomBarMiuixPage`、`FloatingChatFooterMiuixPage`、`FloatingChatTopBarMiuixPage`、`HomeGlassMiuixPages`、`MiuixSettingsPage`、`MiuixSettingsPageSections`、`QuickToolbarMiuixPage`），共 46 行；v3 统计 55 处 | grep 关键词复核（口径不同） |
| 12 | `miuix-preference` / `miuix-squircle` 已引入未用 | `app/build.gradle.kts:129-130`；全仓 `.kt/.java` 里 `Squircle` / `SwitchPreference` 等引用 0 次 | grep 计数 |
| 13 | `miuix-blur` 实际使用 | `top.yukonga.miuix.kmp.blur` 相关 import 35 处 | grep 计数 |
| 14 | API 33 玻璃门槛 | `UI/MiuixSettingsPage.kt:612` `isLiquidGlassSupported()`；`app/build.gradle.kts:18` `minSdk = 27` | sed 读 |
| 15 | 玻璃样式参数类 | `LiquidGlassCardDrawable.kt:33` `LiquidGlassCardStyle`、`:57` 类、`:63` `styleProvider`、`:97` `rimPaint.strokeWidth`、`:355` `peakAlpha`、`:409/:411` fill 色、`:462` `rimColors`；`ChatLiquidGlassSurface.kt:95` `ChatLiquidGlassParams`、`:101` specular、`:158` rimBrush | sed 读 |
| 16 | 气泡默认值 | `MessageBubbleSettings.kt`：`DEFAULT_LIQUID_CORNER_RADIUS=24`、`BLUR=6`、`REFRACTION=0`、`BG_ALPHA=24`、`VERTICAL_GAP=2`、`VERTICAL_PADDING=7`；`:74` `resetLiquidStyle` | 读文件 |
| 17 | 其他组件默认值 | `FloatingChatTopBarSettings`（blur 6 / alpha 24 / refraction 14 / corner 24）；`FloatingChatFooterSettings`（blur 6 / alpha 24 / refraction 30 / corner 24 / menu 24-6-14-24）；`QuickToolbarSettings`（alpha 28 / refraction 12 / corner 24）；`HomeListCardSettings`（corner 48 / blur 6 / refraction 0 / alpha 24 / profile 24）；`HomeTopMenuSettings`（24 / 6 / 14 / 24）；`FloatingBottomBarSettings`（blur 8） | 读 6 个 Settings 文件 |
| 18 | 气泡渲染入口 | `MessageBubbleFeature.kt:68` `MessageBubbleRenderer`、`:88` `liquidPrefListener`、`:136` 注册监听、`:1462-1498` 气泡资源名（`bkl`/`bkg`/`kpw`/`brp`/`brl`/`bro`/`bs0`/`bs2`） | sed 读 |
| 19 | 执行器 & `updateConfig` | `FloatingChatFooterController.kt:125` 类 / `:302` updateConfig / `:580` clearFooter；`FloatingContextMenuController.kt:114` / `:464`；`FloatingChatTopBarController.kt:105` / `:324`；`QuickToolbarOverlay.kt:92` / `:240`；`HomeListCardFeature.kt:85` / `:477` / `:538` / `:2755`；`HomeTopMenuFeature.kt:51`；`CustomBottomBarFeature.kt:132` | sed 读 |
| 20 | 现有 prefs 监听 / 热更新模式 | `FloatingChatFooterFeature.kt:121`（listener）/`:154`（注册）/`:298`（反注册）/`:368`（updateConfig）；`FloatingChatTopBarFeature.kt:117/144/248/313`；全 items 里 26 个文件有 `registerOnSharedPreferenceChangeListener` | grep |
| 21 | 版本 API / 缓存键 / 指纹复用点 | `WeChatVersionApi.java:145-165` `buildCacheKey`（含 clientVersion/tinkerId/patchId/sourceLastModified/classLoaderHash）；`:134-136`；`DexCacheIdentity.kt:7-13`（`take(7)`）；`DexInstallScheduler.kt:21-22`（6 次重试 / 60s 上限） | sed 读 |
| 22 | 版本注释证据 8.0.49 / 8.0.81 | `FloatingChatFooterController.kt:123`；`FloatingChatTopBarController.kt:103`；`QuickToolbarDexFinder.kt:204`；标题容器 id 注释 `FloatingChatTopBarController.kt:1727-1728`（0x7f090123 / 0x7f0a013b） | sed 读 |
| 23 | 单版本硬门槛的现状写法 | `EmojiCollectionLimitFeature.kt:29-31`（`versionName != "8.0.80"` 或 `versionCode != 3220L` 即 return）；`UI/MiuixSettingsPage.kt:4749`（“仅支持微信 8.0.80（3220）”） | sed 读 |
| 24 | 版本对照表 / 环境变量 | `docs/AI_CODING_TUTORIAL.md:627-634`（8.0.49=2600 … 8.0.76=3140）；`:640` 起 `export WECHAT_APK_8049=…` | sed 读 |
| 25 | 未验证版本的处理纪律 | `docs/FEATURE_FRAMEWORK.md:198` 横向清单；`:220` 「8.0.78 仅登记，已有已验证记录不自动扩展」 | sed 读 |
| 26 | 配置备份格式与范围 | `UI/MiuixSettingsPage.kt:2649` `HchatConfigBackup`、`:2660-2730` `prefsNames`（缺 6 个玻璃 prefs）、`:2750` `format`、`:2763` 导入 | sed 读 + grep |
| 27 | 存储实现 | `preferences/HchatStorage.kt`（`FastKV` / `storageDir = dataDir/Hchat`，`:56`） | 读文件 |
| 28 | 文本颜色功能默认 | `MessageTextColorSettings.kt`（4 键 + 默认 `#FF000000` / `#FFFFFFFF` 等）；`HomeTextColorSettings.kt`（`DEFAULT_TITLE_COLOR` / `DEFAULT_SUBTITLE_COLOR` 均为空串 = 不覆盖） | 读文件 |
| 29 | 气泡槽位枚举（14） | `MessageBubbleSettings.kt` `MessageBubbleSlot`（14 个：左/右 × 浅/深 × 普通/红包/转账/系统） | 读文件 |
| 30 | `max`/`min` 等注入点 | `UI/MiuixSettingsPage.kt:1230-1234`（`CompositionLocalProvider` → `HchatMiuixTheme`）；`:2926` `remember(configVersion)` | sed 读 |
| 31 | `squircle` 以外可用的 `LiquidGlass.kt` | `UI/LiquidGlass.kt:11` `vibrancy()`、`:19` `lens()` | grep |
| 32 | `HomeListCardFeature.kt` 体积 | 4,218 行（v3 记为 177 KB）；`MessageBubbleFeature.kt` 1,500 行、`FloatingChatFooterController.kt` 2,023 行、`FloatingChatTopBarController.kt` 2,518 行、`QuickToolbarOverlay.kt` 1,047 行、`FloatingContextMenuController.kt` 1,183 行 | `wc -l` |

---

## 附录 B `Cover-Light.hctheme.json` 全文

见随附文件 `Hchat-主题包示例/Cover-Light.hctheme.json`（下方为同内容）。

```json
{
  "format": "HchatTheme",
  "schemaVersion": 1,
  "id": "cover.light",
  "name": "Cover Light",
  "version": "1.0.0",
  "appearance": "light",
  "author": "Hchat 美化（示例）",
  "description": "由 Cover.png 浅色两屏（① 对话列表 / ② 会话页）采样生成的浅色主题；pendingCalibration 中的项待高清截图校准。",
  "tags": [
    "light",
    "cover",
    "sample"
  ],
  "reference": {
    "image": "Cover.png",
    "source": "Telegram X Redesign 封面（Figma Community，CC BY 4.0）",
    "screens": [
      "light.chatList",
      "light.chat"
    ],
    "sampledAt": "2026-12-25"
  },
  "pendingCalibration": [
    "bubbleTailRadius",
    "radiusControl"
  ],
  "tokens": {
    "page": "#FAFAFA",
    "surface": "#FFFFFF",
    "surfaceAlt": "#F5F5F5",
    "surfaceRaised": "#FFFFFF",
    "surfaceSunken": "#EFEFEF",
    "textPrimary": "#14171F",
    "textSecondary": "#7B7B7B",
    "textTertiary": "#B2B2B2",
    "accent": "#5E80F1",
    "onAccent": "#FFFFFF",
    "accentSoft": "#E8EBFD",
    "bubbleIn": "#EBEBEB",
    "bubbleOut": "#CFD8F2",
    "bubbleInText": "#14171F",
    "bubbleOutText": "#14171F",
    "divider": "#ECEEF3",
    "danger": "#D93025",
    "success": "#2FB36D",
    "glassTint": "#FFFFFF",
    "glassRim": "#FFFFFF",
    "radiusBubble": 20,
    "bubbleTailRadius": 6,
    "radiusCard": 24,
    "radiusControl": 14,
    "radiusInput": 12,
    "radiusMenu": 24,
    "radiusPill": 999,
    "blurLevel": 6,
    "glassAlpha": 24,
    "refractionLevel": 14,
    "dispersion": false,
    "glassStrokeWidth": 0.7,
    "glassHighlight": 100,
    "glassShadow": 100,
    "strokeWidth": 0,
    "strokeColor": "#ECEEF3",
    "fontSizeRowTitle": 15,
    "fontSizeRowSubtitle": 12,
    "fontSizeCaption": 11,
    "spacePagePaddingH": 16,
    "spaceCardPaddingH": 12,
    "spaceRowPaddingV": 14,
    "spaceCardGap": 12,
    "dividerInset": 16
  },
  "components": {
    "settings.card": {
      "radiusCard": 24,
      "strokeWidth": 0
    },
    "settings.inputRow": {
      "radiusInput": 12
    },
    "settings.bottomAction": {
      "radiusPill": 999
    },
    "widget.messageBubble": {
      "radiusBubble": 20,
      "bubbleTailRadius": 6,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 0,
      "dispersion": false,
      "bubbleInText": "#14171F",
      "bubbleOutText": "#14171F"
    },
    "widget.homeListCard": {
      "radiusCard": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 0
    },
    "widget.homeListCard.profile": {
      "radiusCard": 24
    },
    "widget.floatingFooter": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 30
    },
    "widget.floatingTopBar": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 14
    },
    "widget.quickToolbar": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 28,
      "refractionLevel": 12
    },
    "widget.homeTopMenu": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 14
    },
    "widget.contextMenu": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 14
    },
    "widget.floatingBottomBar": {
      "blurLevel": 8
    }
  },
  "scenes": {
    "chat": {
      "tokens": {
        "bubbleIn": "#EBEBEB",
        "bubbleOut": "#CFD8F2",
        "page": "#FAFAFA"
      },
      "components": {
        "widget.messageBubble": {
          "radiusBubble": 20,
          "bubbleTailRadius": 6
        }
      }
    },
    "settings": {
      "tokens": {
        "spacePagePaddingH": 16,
        "dividerInset": 16,
        "surface": "#FFFFFF"
      }
    }
  }
}
```

---

## 附录 C `Cover-Dark.hctheme.json` 全文

见随附文件 `Hchat-主题包示例/Cover-Dark.hctheme.json`（下方为同内容）。

```json
{
  "format": "HchatTheme",
  "schemaVersion": 1,
  "id": "cover.dark",
  "name": "Cover Dark",
  "version": "1.0.0",
  "appearance": "dark",
  "author": "Hchat 美化（示例）",
  "description": "由 Cover.png 深色两屏（③ 个人资料 / ④ 音乐播放器）采样生成的深色主题；封面没有深色聊天截图，气泡与部分灰阶为派生值，标在 pendingCalibration。",
  "tags": [
    "dark",
    "cover",
    "sample"
  ],
  "reference": {
    "image": "Cover.png",
    "source": "Telegram X Redesign 封面（Figma Community，CC BY 4.0）",
    "screens": [
      "dark.profile",
      "dark.player"
    ],
    "sampledAt": "2026-12-25"
  },
  "pendingCalibration": [
    "surfaceAlt",
    "surfaceSunken",
    "textTertiary",
    "accentSoft",
    "bubbleIn",
    "bubbleOut",
    "divider",
    "danger",
    "success",
    "glassTint",
    "onAccent"
  ],
  "tokens": {
    "page": "#232323",
    "surface": "#373737",
    "surfaceAlt": "#2E2E2E",
    "surfaceRaised": "#4B4B4B",
    "surfaceSunken": "#2A2A2A",
    "textPrimary": "#FFFFFF",
    "textSecondary": "#A0A0A0",
    "textTertiary": "#7C7C7C",
    "accent": "#90A8F8",
    "onAccent": "#14171F",
    "accentSoft": "#2A3550",
    "bubbleIn": "#373737",
    "bubbleOut": "#444B63",
    "bubbleInText": "#FFFFFF",
    "bubbleOutText": "#FFFFFF",
    "divider": "#3A3A3A",
    "danger": "#FF6B5E",
    "success": "#4CC38A",
    "glassTint": "#2C2C2E",
    "glassRim": "#FFFFFF",
    "radiusBubble": 20,
    "bubbleTailRadius": 6,
    "radiusCard": 24,
    "radiusControl": 14,
    "radiusInput": 12,
    "radiusMenu": 24,
    "radiusPill": 999,
    "blurLevel": 6,
    "glassAlpha": 24,
    "refractionLevel": 14,
    "dispersion": false,
    "glassStrokeWidth": 0.7,
    "glassHighlight": 100,
    "glassShadow": 100,
    "strokeWidth": 0,
    "strokeColor": "#3A3A3A",
    "fontSizeRowTitle": 15,
    "fontSizeRowSubtitle": 12,
    "fontSizeCaption": 11,
    "spacePagePaddingH": 16,
    "spaceCardPaddingH": 12,
    "spaceRowPaddingV": 14,
    "spaceCardGap": 12,
    "dividerInset": 16
  },
  "components": {
    "settings.card": {
      "radiusCard": 24,
      "strokeWidth": 0
    },
    "settings.inputRow": {
      "radiusInput": 12
    },
    "settings.bottomAction": {
      "radiusPill": 999
    },
    "widget.messageBubble": {
      "radiusBubble": 20,
      "bubbleTailRadius": 6,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 0,
      "dispersion": false,
      "bubbleInText": "#FFFFFF",
      "bubbleOutText": "#FFFFFF"
    },
    "widget.homeListCard": {
      "radiusCard": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 0
    },
    "widget.homeListCard.profile": {
      "radiusCard": 24
    },
    "widget.floatingFooter": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 30
    },
    "widget.floatingTopBar": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 14
    },
    "widget.quickToolbar": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 28,
      "refractionLevel": 12
    },
    "widget.homeTopMenu": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 14
    },
    "widget.contextMenu": {
      "radiusControl": 24,
      "blurLevel": 6,
      "glassAlpha": 24,
      "refractionLevel": 14
    },
    "widget.floatingBottomBar": {
      "blurLevel": 8
    }
  },
  "scenes": {
    "chat": {
      "tokens": {
        "bubbleIn": "#373737",
        "bubbleOut": "#444B63",
        "page": "#232323"
      },
      "components": {
        "widget.messageBubble": {
          "radiusBubble": 20,
          "bubbleTailRadius": 6
        }
      }
    },
    "settings": {
      "tokens": {
        "spacePagePaddingH": 16,
        "dividerInset": 16,
        "surface": "#373737"
      }
    }
  }
}
```

---

## 附录 D 交付文件与自检记录

**交付文件（工作目录 `C:/Users/Administrator/Documents/Loomy Workspace/`）**

| 文件 | 说明 |
|---|---|
| `Hchat-主题包Schema与适配层设计.md` | 本文档 |
| `Hchat-主题包示例/Cover-Light.hctheme.json` | 浅色主题包（完整 44 token + 组件/场景覆盖） |
| `Hchat-主题包示例/Cover-Dark.hctheme.json` | 深色主题包（完整 44 token + 组件/场景覆盖） |
| `Hchat-主题包示例/hctheme.schema.json` | JSON Schema 2020-12（结构 + 原子值类型校验） |

**自检记录（2026-12-25）**

| 检查 | 方法 | 结果 |
|---|---|---|
| JSON 语法 | `json.load` 两份样例 + schema | 全部通过 |
| 结构校验 | `jsonschema.Draft202012Validator` 对 `hctheme.schema.json` | 两份样例 0 error |
| 语义校验（原型 `HchatThemeValidator`） | token 名/类型/范围/颜色格式/对比度/pendingCalibration | `fatal = []`，`warn = []`（两份都通过） |
| 文档内联示例 | 子主题（`extends: cover.light`）与双外观（`variants`）两条片段同样过 schema + 语义校验 | 通过 |
| 默认值一致性 | 两份样例的 `tokens` 键集合 = 注册表 44 个（无缺无多） | 通过 |
| 文档内代码围栏 | 统计文件内围栏行（行首三个反引号）成对闭合 | 通过 |
| 数字一致性 | 「44 token」「18 组件 / 5 场景」「13 槽位」「4 期」在文中出现一致 | 通过 |

> 备注：校验用的 Python 脚本是临时工具（放在 `_tmp_analysis/`，不属于交付物）；其规则与 §2.3 / §2.7 一一对应，P1 落地时翻译成 Kotlin 单测。
