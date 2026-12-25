package h.Hchat.ui.theme

import org.json.JSONObject

/**
 * 主题包（.hctheme.json）解析与校验。
 *
 * - 结构错误、未知顶层字段、未知 componentId / sceneId、token 类型错误 → fatal（整包拒绝）；
 * - 未知 token、越界数值（钳制）、待校准项 → warning；
 * - fatal 为空才产出 [HchatThemePack]；校验失败请由调用方回落到内置默认。
 */
internal object HchatThemeParser {

    private const val FORMAT = "HchatTheme"
    private const val MAX_TEXT_LENGTH = 262_144

    private val ID_PATTERN = Regex("^[a-z0-9]+(\\.[a-z0-9][a-z0-9-]*)*$")
    private val VERSION_PATTERN = Regex("^\\d+\\.\\d+\\.\\d+$")
    private val COLOR_PATTERN = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")

    private val TOP_LEVEL_KEYS = setOf(
        "format", "schemaVersion", "id", "name", "version", "appearance",
        "extends", "author", "description", "tags", "reference",
        "pendingCalibration", "requires", "tokens", "components", "scenes", "variants", "legacy", "assets"
    )

    private val BUBBLE_ASSET_KEYS = setOf(
        "left_light", "right_light", "left_dark", "right_dark",
        "red_packet_left_light", "red_packet_right_light", "red_packet_left_dark", "red_packet_right_dark",
        "transfer_left_light", "transfer_right_light", "transfer_left_dark", "transfer_right_dark",
        "system_light", "system_dark"
    )

    private val BOTTOM_BAR_ICON_KEYS = setOf("wechat", "contacts", "discover", "me")

    private val ASSET_PATH_PATTERN = Regex("^[A-Za-z0-9_\\-]+(/[A-Za-z0-9_.\\-]+)*\\.[A-Za-z0-9]+$")

    private class Context {
        val fatal = ArrayList<String>()
        val warnings = ArrayList<String>()
    }

    fun parse(text: String?): HchatThemeParseResult {
        val ctx = Context()
        val content = text?.trim().orEmpty()
        if (content.isEmpty()) {
            ctx.fatal += "主题包内容为空"
            return result(null, ctx)
        }
        if (content.length > MAX_TEXT_LENGTH) {
            ctx.fatal += "主题包超过 256 KB 上限"
            return result(null, ctx)
        }
        val root: JSONObject = try {
            JSONObject(content)
        } catch (t: Throwable) {
            ctx.fatal += "不是合法的 JSON：${t.message}"
            return result(null, ctx)
        }

        val unknownKeys = ArrayList<String>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in TOP_LEVEL_KEYS) unknownKeys += key
        }
        if (unknownKeys.isNotEmpty()) {
            ctx.fatal += "未知字段：${unknownKeys.joinToString("、")}"
            return result(null, ctx)
        }

        if (root.optString("format") != FORMAT) ctx.fatal += "format 必须为 HchatTheme"
        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion != 1) ctx.fatal += "schemaVersion 必须为 1（当前 $schemaVersion）"
        val id = root.optString("id").trim()
        if (!ID_PATTERN.matches(id)) ctx.fatal += "id 不符合命名规则：$id"
        val name = root.optString("name").trim()
        if (name.isEmpty()) ctx.fatal += "name 不能为空"
        val version = root.optString("version").trim()
        if (!VERSION_PATTERN.matches(version)) ctx.fatal += "version 需为 x.y.z：$version"
        val appearance = HchatThemeAppearance.fromWire(root.optString("appearance").trim())
        if (appearance == null) {
            ctx.fatal += "appearance 必须为 light/dark/both"
            return result(null, ctx)
        }
        val rawExtends = root.optString("extends").trim()
        val extendsId = if (rawExtends.isEmpty()) null else rawExtends
        if (extendsId != null && !ID_PATTERN.matches(extendsId)) ctx.fatal += "extends 不符合命名规则：$extendsId"
        val description = root.optString("description").trim()

        val tokensObj = root.optJSONObject("tokens")
        if (tokensObj == null) {
            ctx.fatal += "缺少 tokens"
            return result(null, ctx)
        }
        val tokens = parseTokenMap(tokensObj, "tokens", ctx)

        val components = LinkedHashMap<String, Map<String, HchatTokenValue>>()
        val componentsObj = root.optJSONObject("components")
        if (componentsObj != null) {
            val componentKeys = componentsObj.keys()
            while (componentKeys.hasNext()) {
                val componentId = componentKeys.next()
                if (componentId !in HchatTokenRegistry.componentIds) {
                    ctx.fatal += "未知 componentId：$componentId"
                    continue
                }
                val item = componentsObj.optJSONObject(componentId)
                if (item == null) {
                    ctx.fatal += "components.$componentId 需为对象"
                    continue
                }
                components[componentId] = parseTokenMap(item, "components.$componentId", ctx)
            }
        } else if (root.has("components")) {
            ctx.fatal += "components 需为对象"
        }

        val scenes = LinkedHashMap<String, HchatSceneOverlay>()
        val scenesObj = root.optJSONObject("scenes")
        if (scenesObj != null) {
            val sceneKeys = scenesObj.keys()
            while (sceneKeys.hasNext()) {
                val sceneId = sceneKeys.next()
                if (sceneId !in HchatTokenRegistry.sceneIds) {
                    ctx.fatal += "未知 sceneId：$sceneId"
                    continue
                }
                val item = scenesObj.optJSONObject(sceneId)
                if (item == null) {
                    ctx.fatal += "scenes.$sceneId 需为对象"
                    continue
                }
                var sceneTokens: Map<String, HchatTokenValue> = emptyMap()
                val sceneComponents = LinkedHashMap<String, Map<String, HchatTokenValue>>()
                val innerKeys = item.keys()
                while (innerKeys.hasNext()) {
                    val innerKey = innerKeys.next()
                    when (innerKey) {
                        "tokens" -> {
                            val tokenObj = item.optJSONObject("tokens")
                            if (tokenObj == null) {
                                ctx.fatal += "scenes.$sceneId.tokens 需为对象"
                            } else {
                                sceneTokens = parseTokenMap(tokenObj, "scenes.$sceneId.tokens", ctx)
                            }
                        }
                        "components" -> {
                            val compObj = item.optJSONObject("components")
                            if (compObj == null) {
                                ctx.fatal += "scenes.$sceneId.components 需为对象"
                            } else {
                                val compKeys = compObj.keys()
                                while (compKeys.hasNext()) {
                                    val componentId = compKeys.next()
                                    if (componentId !in HchatTokenRegistry.componentIds) {
                                        ctx.fatal += "未知 componentId：scenes.$sceneId.components.$componentId"
                                        continue
                                    }
                                    val compItem = compObj.optJSONObject(componentId)
                                    if (compItem == null) {
                                        ctx.fatal += "scenes.$sceneId.components.$componentId 需为对象"
                                        continue
                                    }
                                    sceneComponents[componentId] = parseTokenMap(
                                        compItem,
                                        "scenes.$sceneId.components.$componentId",
                                        ctx
                                    )
                                }
                            }
                        }
                        else -> ctx.fatal += "scenes.$sceneId 未知字段：$innerKey"
                    }
                }
                scenes[sceneId] = HchatSceneOverlay(sceneTokens, sceneComponents)
            }
        } else if (root.has("scenes")) {
            ctx.fatal += "scenes 需为对象"
        }

        val variants = LinkedHashMap<HchatThemeAppearance, Map<String, HchatTokenValue>>()
        val variantsObj = root.optJSONObject("variants")
        if (variantsObj != null) {
            val variantKeys = variantsObj.keys()
            while (variantKeys.hasNext()) {
                val variantName = variantKeys.next()
                val variantAppearance = HchatThemeAppearance.fromWire(variantName)
                if (variantAppearance == null || variantAppearance == HchatThemeAppearance.BOTH) {
                    ctx.fatal += "variants 只允许 light/dark：$variantName"
                    continue
                }
                val item = variantsObj.optJSONObject(variantName)
                if (item == null) {
                    ctx.fatal += "variants.$variantName 需为对象"
                    continue
                }
                var variantTokens: Map<String, HchatTokenValue> = emptyMap()
                val innerKeys = item.keys()
                while (innerKeys.hasNext()) {
                    val innerKey = innerKeys.next()
                    if (innerKey == "tokens") {
                        val tokenObj = item.optJSONObject("tokens")
                        if (tokenObj == null) {
                            ctx.fatal += "variants.$variantName.tokens 需为对象"
                        } else {
                            variantTokens = parseTokenMap(tokenObj, "variants.$variantName.tokens", ctx)
                        }
                    } else {
                        ctx.fatal += "variants.$variantName 只允许 tokens：$innerKey"
                    }
                }
                variants[variantAppearance] = variantTokens
            }
        } else if (root.has("variants")) {
            ctx.fatal += "variants 需为对象"
        }
        if (appearance == HchatThemeAppearance.BOTH &&
            (!variants.containsKey(HchatThemeAppearance.LIGHT) || !variants.containsKey(HchatThemeAppearance.DARK))
        ) {
            ctx.fatal += "appearance=both 需要 variants.light 与 variants.dark"
        }

        val legacy = LinkedHashMap<String, Map<String, HchatLegacyValue>>()
        val legacyObj = root.optJSONObject("legacy")
        if (legacyObj != null) {
            val prefsKeys = legacyObj.keys()
            while (prefsKeys.hasNext()) {
                val prefsName = prefsKeys.next()
                if (!HchatThemeBindings.allowsLegacy(prefsName)) {
                    ctx.fatal += "legacy 不允许覆盖该配置：$prefsName"
                    continue
                }
                val item = legacyObj.optJSONObject(prefsName)
                if (item == null) {
                    ctx.fatal += "legacy.$prefsName 需为对象"
                    continue
                }
                val values = LinkedHashMap<String, HchatLegacyValue>()
                val itemKeys = item.keys()
                while (itemKeys.hasNext()) {
                    val key = itemKeys.next()
                    val raw = item.opt(key)
                    val parsedValue: HchatLegacyValue? = when (raw) {
                        is Boolean -> HchatLegacyValue.Flag(raw)
                        is Number -> {
                            val asDouble = raw.toDouble()
                            val asInt = asDouble.toInt()
                            if (asDouble == asInt.toDouble()) {
                                HchatLegacyValue.Num(asInt)
                            } else {
                                ctx.fatal += "legacy.$prefsName.$key 需要整数"
                                null
                            }
                        }
                        is String -> HchatLegacyValue.Text(raw)
                        else -> {
                            ctx.fatal += "legacy.$prefsName.$key 只支持数值/布尔/字符串"
                            null
                        }
                    }
                    if (parsedValue != null) values[key] = parsedValue
                }
                legacy[prefsName] = values
            }
        } else if (root.has("legacy")) {
            ctx.fatal += "legacy 需为对象"
        }

        val assets = LinkedHashMap<String, String>()
        val assetsObj = root.optJSONObject("assets")
        if (assetsObj != null) {
            val assetKeys = assetsObj.keys()
            while (assetKeys.hasNext()) {
                val key = assetKeys.next()
                when (key) {
                    "chatBackground" -> {
                        val path = assetsObj.optString(key, "").trim()
                        if (path.isEmpty()) {
                            ctx.fatal += "assets.chatBackground 不能为空"
                        } else if (!ASSET_PATH_PATTERN.matches(path)) {
                            ctx.fatal += "assets.chatBackground 路径非法：$path"
                        } else {
                            assets["chatBackground"] = path
                        }
                    }
                    "bubbles" -> parseAssetGroup(assetsObj.optJSONObject(key), "assets.bubbles", "bubble.", BUBBLE_ASSET_KEYS, assets, ctx)
                    "bottomBarIcons" -> parseAssetGroup(assetsObj.optJSONObject(key), "assets.bottomBarIcons", "bottomBarIcon.", BOTTOM_BAR_ICON_KEYS, assets, ctx)
                    else -> ctx.warnings += "assets：未知分类「$key」已忽略"
                }
            }
        } else if (root.has("assets")) {
            ctx.fatal += "assets 需为对象"
        }

        val pendingCalibration = ArrayList<String>()
        val pendingArray = root.optJSONArray("pendingCalibration")
        if (pendingArray != null) {
            for (index in 0 until pendingArray.length()) {
                val item = pendingArray.optString(index, "")
                if (item.isNotBlank()) pendingCalibration += item
            }
        }

        if (ctx.fatal.isNotEmpty()) return result(null, ctx)
        val pack = HchatThemePack(
            id = id,
            name = name,
            version = version,
            appearance = appearance,
            extendsId = extendsId,
            description = description,
            tokens = tokens,
            components = components,
            scenes = scenes,
            variants = variants,
            pendingCalibration = pendingCalibration,
            legacy = legacy,
            assets = assets
        )
        return result(pack, ctx)
    }

    private fun parseAssetGroup(
        obj: JSONObject?,
        where: String,
        keyPrefix: String,
        allowed: Set<String>,
        out: MutableMap<String, String>,
        ctx: Context
    ) {
        if (obj == null) {
            ctx.fatal += "$where 需为对象"
            return
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name !in allowed) {
                ctx.warnings += "$where：未知项「$name」已忽略"
                continue
            }
            val path = obj.optString(name, "").trim()
            if (path.isEmpty() || !ASSET_PATH_PATTERN.matches(path)) {
                ctx.fatal += "$where.$name 路径非法：$path"
                continue
            }
            out[keyPrefix + name] = path
        }
    }

    private fun parseTokenMap(
        obj: JSONObject,
        where: String,
        ctx: Context
    ): Map<String, HchatTokenValue> {
        val out = LinkedHashMap<String, HchatTokenValue>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val token = keys.next()
            val spec = HchatTokenRegistry.spec(token)
            if (spec == null) {
                ctx.warnings += "$where：未知 token「$token」已忽略"
                continue
            }
            val parsed = parseTokenValue(spec, obj.opt(token), where, ctx)
            if (parsed != null) out[token] = parsed
        }
        return out
    }

    private fun parseTokenValue(
        spec: HchatTokenSpec,
        raw: Any?,
        where: String,
        ctx: Context
    ): HchatTokenValue? {
        val label = "$where.${spec.name}"
        when (spec.kind) {
            HchatTokenKind.COLOR -> {
                if (raw !is String) {
                    ctx.fatal += "$label 需要颜色字符串"
                    return null
                }
                val value = raw.trim()
                if (!COLOR_PATTERN.matches(value)) {
                    ctx.fatal += "$label 颜色格式非法：$value"
                    return null
                }
                return HchatTokenValue.ColorValue(parseHchatHexColor(value))
            }
            HchatTokenKind.BOOL -> {
                if (raw !is Boolean) {
                    ctx.fatal += "$label 需要布尔值"
                    return null
                }
                return HchatTokenValue.FlagValue(raw)
            }
            HchatTokenKind.INT, HchatTokenKind.FLOAT -> {
                if (raw !is Number) {
                    ctx.fatal += "$label 需要数值"
                    return null
                }
                val value = raw.toFloat()
                if (spec.kind == HchatTokenKind.INT && value != value.toInt().toFloat()) {
                    ctx.fatal += "$label 需要整数"
                    return null
                }
                if (value < spec.min || value > spec.max) {
                    val clamped = value.coerceIn(spec.min, spec.max)
                    ctx.warnings += "$label=$value 超出 [${spec.min.toInt()}, ${spec.max.toInt()}]，已钳制为 ${clamped.toInt()}"
                    return HchatTokenValue.NumberValue(clamped)
                }
                return HchatTokenValue.NumberValue(value)
            }
        }
        return null
    }

    private fun result(pack: HchatThemePack?, ctx: Context): HchatThemeParseResult {
        val report = HchatThemeReport(
            ok = pack != null && ctx.fatal.isEmpty(),
            fatal = ctx.fatal.toList(),
            warnings = ctx.warnings.toList()
        )
        return HchatThemeParseResult(pack, report)
    }
}