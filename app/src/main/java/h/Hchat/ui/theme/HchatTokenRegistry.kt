package h.Hchat.ui.theme

/** 主题 token 注册表：名称、类型、范围、默认值（浅/深）的唯一真源。新增 token 需要在这里登记并随模块发版。 */
internal object HchatTokenRegistry {

    val componentIds: Set<String> = setOf(
        "settings.card",
        "settings.switchRow",
        "settings.inputRow",
        "settings.colorPicker",
        "settings.bottomAction",
        "settings.groupRow",
        "settings.slider",
        "widget.messageBubble",
        "widget.homeListCard",
        "widget.homeListCard.profile",
        "widget.floatingFooter",
        "widget.floatingTopBar",
        "widget.quickToolbar",
        "widget.homeTopMenu",
        "widget.contextMenu",
        "widget.floatingBottomBar",
        "widget.customBottomBar",
        "widget.avatar.round"
    )

    val sceneIds: Set<String> = setOf("settings", "home", "chat", "profile", "popup")

    val specs: List<HchatTokenSpec> = listOf(
        color("page", "#FAFAFA", "#232323"),
        color("surface", "#FFFFFF", "#373737"),
        color("surfaceAlt", "#F5F5F5", "#2E2E2E"),
        color("surfaceRaised", "#FFFFFF", "#4B4B4B"),
        color("surfaceSunken", "#EFEFEF", "#2A2A2A"),
        color("textPrimary", "#14171F", "#FFFFFF"),
        color("textSecondary", "#7B7B7B", "#A0A0A0"),
        color("textTertiary", "#B2B2B2", "#7C7C7C"),
        color("accent", "#5E80F1", "#90A8F8"),
        color("onAccent", "#FFFFFF", "#14171F"),
        color("accentSoft", "#E8EBFD", "#2A3550"),
        color("bubbleIn", "#EBEBEB", "#373737"),
        color("bubbleOut", "#CFD8F2", "#444B63"),
        color("bubbleInText", "#14171F", "#FFFFFF"),
        color("bubbleOutText", "#14171F", "#FFFFFF"),
        color("divider", "#ECEEF3", "#3A3A3A"),
        color("danger", "#D93025", "#FF6B5E"),
        color("success", "#2FB36D", "#4CC38A"),
        color("glassTint", "#FFFFFF", "#2C2C2E"),
        color("glassRim", "#FFFFFF", "#FFFFFF"),
        color("backdropCard", "#99FFFFFF", "#40FFFFFF"),
        color("backdropBar", "#EBFFFFFF", "#26000000"),
        int("radiusBubble", 6, 32, 24, 24),
        int("bubbleTailRadius", 0, 16, 0, 0),
        int("radiusCard", 8, 36, 18, 18),
        int("radiusControl", 8, 32, 24, 24),
        int("radiusInput", 6, 24, 10, 10),
        int("radiusMenu", 8, 32, 24, 24),
        int("radiusPill", 999, 999, 999, 999),
        int("blurLevel", 0, 40, 6, 6),
        int("glassAlpha", 0, 100, 24, 24),
        int("refractionLevel", 0, 36, 14, 14),
        flag("dispersion", false, false),
        flag("glassEnabled", true, true),
        int("bubbleGap", -8, 16, 2, 2),
        int("bubblePaddingV", 2, 14, 7, 7),
        float("glassStrokeWidth", 0f, 4f, 0.7f, 0.7f),
        int("glassHighlight", 0, 150, 100, 100),
        int("glassShadow", 0, 150, 100, 100),
        float("strokeWidth", 0f, 4f, 0f, 0f),
        color("strokeColor", "#ECEEF3", "#3A3A3A"),
        int("fontSizeRowTitle", 13, 18, 15, 15),
        int("fontSizeRowSubtitle", 10, 15, 12, 12),
        int("fontSizeCaption", 9, 13, 11, 11),
        int("spacePagePaddingH", 8, 24, 16, 16),
        int("spaceCardPaddingH", 8, 20, 12, 12),
        int("spaceRowPaddingV", 8, 18, 14, 14),
        int("spaceCardGap", 6, 20, 12, 12),
        int("dividerInset", 0, 24, 16, 16),

    )

    private val specByName: Map<String, HchatTokenSpec> = specs.associateBy { it.name }

    fun spec(name: String): HchatTokenSpec? = specByName[name]

    fun isKnownToken(name: String): Boolean = specByName.containsKey(name)

    fun defaultFor(name: String, dark: Boolean): HchatTokenValue? {
        val item = specByName[name] ?: return null
        return if (dark) item.darkDefault else item.lightDefault
    }

    private fun color(name: String, light: String, dark: String): HchatTokenSpec =
        HchatTokenSpec(
            name = name,
            kind = HchatTokenKind.COLOR,
            min = 0f,
            max = 0f,
            lightDefault = HchatTokenValue.ColorValue(parseHchatHexColor(light)),
            darkDefault = HchatTokenValue.ColorValue(parseHchatHexColor(dark))
        )

    private fun int(name: String, min: Int, max: Int, light: Int, dark: Int): HchatTokenSpec =
        HchatTokenSpec(
            name = name,
            kind = HchatTokenKind.INT,
            min = min.toFloat(),
            max = max.toFloat(),
            lightDefault = HchatTokenValue.NumberValue(light.toFloat()),
            darkDefault = HchatTokenValue.NumberValue(dark.toFloat())
        )

    private fun float(name: String, min: Float, max: Float, light: Float, dark: Float): HchatTokenSpec =
        HchatTokenSpec(
            name = name,
            kind = HchatTokenKind.FLOAT,
            min = min,
            max = max,
            lightDefault = HchatTokenValue.NumberValue(light),
            darkDefault = HchatTokenValue.NumberValue(dark)
        )

    private fun flag(name: String, light: Boolean, dark: Boolean): HchatTokenSpec =
        HchatTokenSpec(
            name = name,
            kind = HchatTokenKind.BOOL,
            min = 0f,
            max = 0f,
            lightDefault = HchatTokenValue.FlagValue(light),
            darkDefault = HchatTokenValue.FlagValue(dark)
        )
}
