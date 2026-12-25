package h.Hchat.ui.theme

/**
 * 主题 token → 旧「美化」功能 SharedPreferences 键的绑定表。
 *
 * - 只有被绑定的键才由主题接管；未绑定的键（包括功能开关 `enable` 等）仍走原有配置。
 * - 用户改过的键（原始值与该主题启用时的基线不一致）优先于主题，见 [HchatThemeOverlay]。
 * - 主题包还可以用 `legacy` 段直接写任意白名单内的旧键（边距、尺寸、开关等），
 *   用来覆盖 token 没抽出来的参数，做到「美化能改的主题都能改」。
 */
internal object HchatThemeBindings {

    // 美化功能配置文件名（与各 *Settings.PREFS_NAME 一致）
    const val PREFS_BUBBLE = "Hchat_message_bubble_config"
    const val PREFS_MESSAGE_TEXT_COLOR = "Hchat_message_text_color_config"
    const val PREFS_HOME_TEXT_COLOR = "Hchat_home_text_color_config"
    const val PREFS_FOOTER = "Hchat_floating_chat_footer_config"
    const val PREFS_TOPBAR = "Hchat_floating_chat_topbar_config"
    const val PREFS_TOOLBAR = "Hchat_quick_toolbar_config"
    const val PREFS_HOME_LIST = "Hchat_home_list_card_config"
    const val PREFS_HOME_MENU = "Hchat_home_top_menu_config"
    const val PREFS_BOTTOM_BAR = "Hchat_custom_bottom_bar_config"
    const val PREFS_CHAT_TIME = "Hchat_chat_time_style_config"

    // 组件 id（与 HchatTokenRegistry.componentIds 一致）
    private const val C_BUBBLE = "widget.messageBubble"
    private const val C_LIST_CARD = "widget.homeListCard"
    private const val C_PROFILE_CARD = "widget.homeListCard.profile"
    private const val C_FOOTER = "widget.floatingFooter"
    private const val C_TOPBAR = "widget.floatingTopBar"
    private const val C_TOOLBAR = "widget.quickToolbar"
    private const val C_HOME_MENU = "widget.homeTopMenu"
    private const val C_CONTEXT_MENU = "widget.contextMenu"
    private const val C_BOTTOM_BAR = "widget.floatingBottomBar"

    internal class Binding(
        val token: String,
        val component: String? = null,
        val appearance: HchatThemeAppearance? = null
    )

    private fun binding(token: String, component: String? = null, appearance: HchatThemeAppearance? = null) =
        Binding(token, component, appearance)

    private val table: Map<String, Map<String, Binding>> = mapOf(
        PREFS_BUBBLE to mapOf(
            "message_bubble_liquid_corner_radius" to binding("radiusBubble", C_BUBBLE),
            "message_bubble_liquid_blur_radius" to binding("blurLevel", C_BUBBLE),
            "message_bubble_liquid_refraction" to binding("refractionLevel", C_BUBBLE),
            "message_bubble_liquid_dispersion" to binding("dispersion", C_BUBBLE),
            "message_bubble_liquid_bg_alpha" to binding("glassAlpha", C_BUBBLE),
            "message_bubble_liquid_text_color" to binding("bubbleInText", C_BUBBLE),
            "message_bubble_liquid_vertical_gap" to binding("bubbleGap", C_BUBBLE),
            "message_bubble_liquid_vertical_padding" to binding("bubblePaddingV", C_BUBBLE)
        ),
        PREFS_MESSAGE_TEXT_COLOR to mapOf(
            "message_text_color_left_light" to binding(
                "bubbleInText", C_BUBBLE, HchatThemeAppearance.LIGHT
            ),
            "message_text_color_right_light" to binding(
                "bubbleOutText", C_BUBBLE, HchatThemeAppearance.LIGHT
            ),
            "message_text_color_left_dark" to binding(
                "bubbleInText", C_BUBBLE, HchatThemeAppearance.DARK
            ),
            "message_text_color_right_dark" to binding(
                "bubbleOutText", C_BUBBLE, HchatThemeAppearance.DARK
            )
        ),
        PREFS_HOME_TEXT_COLOR to mapOf(
            "home_text_color_title" to binding("textPrimary"),
            "home_text_color_subtitle" to binding("textSecondary")
        ),
        PREFS_FOOTER to mapOf(
            "glass_enabled" to binding("glassEnabled", C_FOOTER),
            "blur_radius" to binding("blurLevel", C_FOOTER),
            "glass_alpha" to binding("glassAlpha", C_FOOTER),
            "refraction" to binding("refractionLevel", C_FOOTER),
            "dispersion" to binding("dispersion", C_FOOTER),
            "corner_radius" to binding("radiusControl", C_FOOTER),
            "menu_corner_radius" to binding("radiusMenu", C_CONTEXT_MENU),
            "menu_blur_radius" to binding("blurLevel", C_CONTEXT_MENU),
            "menu_refraction" to binding("refractionLevel", C_CONTEXT_MENU),
            "menu_dispersion" to binding("dispersion", C_CONTEXT_MENU),
            "menu_bg_alpha" to binding("glassAlpha", C_CONTEXT_MENU),
            "menu_text_color" to binding("textPrimary", C_CONTEXT_MENU)
        ),
        PREFS_TOPBAR to mapOf(
            "glass_enabled" to binding("glassEnabled", C_TOPBAR),
            "blur_radius" to binding("blurLevel", C_TOPBAR),
            "glass_alpha" to binding("glassAlpha", C_TOPBAR),
            "refraction" to binding("refractionLevel", C_TOPBAR),
            "dispersion" to binding("dispersion", C_TOPBAR),
            "corner_radius" to binding("radiusControl", C_TOPBAR)
        ),
        PREFS_TOOLBAR to mapOf(
            "glass_enabled" to binding("glassEnabled", C_TOOLBAR),
            "blur_radius" to binding("blurLevel", C_TOOLBAR),
            "glass_alpha" to binding("glassAlpha", C_TOOLBAR),
            "refraction" to binding("refractionLevel", C_TOOLBAR),
            "dispersion" to binding("dispersion", C_TOOLBAR),
            "corner_radius" to binding("radiusControl", C_TOOLBAR)
        ),
        PREFS_HOME_LIST to mapOf(
            "glass_enabled" to binding("glassEnabled", C_LIST_CARD),
            "corner_radius" to binding("radiusCard", C_LIST_CARD),
            "blur_radius" to binding("blurLevel", C_LIST_CARD),
            "refraction" to binding("refractionLevel", C_LIST_CARD),
            "dispersion" to binding("dispersion", C_LIST_CARD),
            "bg_alpha" to binding("glassAlpha", C_LIST_CARD),
            "text_color" to binding("textPrimary", C_LIST_CARD),
            "menu_glass_enabled" to binding("glassEnabled", C_CONTEXT_MENU),
            "menu_corner_radius" to binding("radiusMenu", C_CONTEXT_MENU),
            "menu_blur_radius" to binding("blurLevel", C_CONTEXT_MENU),
            "menu_refraction" to binding("refractionLevel", C_CONTEXT_MENU),
            "menu_dispersion" to binding("dispersion", C_CONTEXT_MENU),
            "menu_bg_alpha" to binding("glassAlpha", C_CONTEXT_MENU),
            "menu_text_color" to binding("textPrimary", C_CONTEXT_MENU),
            "profile_glass_enabled" to binding("glassEnabled", C_PROFILE_CARD),
            "profile_blur_radius" to binding("blurLevel", C_PROFILE_CARD),
            "profile_corner_radius" to binding("radiusCard", C_PROFILE_CARD),
            "profile_bg_alpha" to binding("glassAlpha", C_PROFILE_CARD),
            "contact_profile_glass_enabled" to binding("glassEnabled", C_PROFILE_CARD),
            "contact_profile_blur_radius" to binding("blurLevel", C_PROFILE_CARD),
            "contact_profile_corner_radius" to binding("radiusCard", C_PROFILE_CARD),
            "contact_profile_bg_alpha" to binding("glassAlpha", C_PROFILE_CARD)
        ),
        PREFS_HOME_MENU to mapOf(
            "glass_enabled" to binding("glassEnabled", C_HOME_MENU),
            "corner_radius" to binding("radiusControl", C_HOME_MENU),
            "blur_radius" to binding("blurLevel", C_HOME_MENU),
            "refraction" to binding("refractionLevel", C_HOME_MENU),
            "dispersion" to binding("dispersion", C_HOME_MENU),
            "bg_alpha" to binding("glassAlpha", C_HOME_MENU),
            "text_color" to binding("textPrimary", C_HOME_MENU)
        ),
        PREFS_BOTTOM_BAR to mapOf(
            "custom_bottom_bar_glass" to binding("glassEnabled", C_BOTTOM_BAR),
            "custom_bottom_bar_blur_radius" to binding("blurLevel", C_BOTTOM_BAR)
        )
    )

    /** 允许 `legacy` 段直接写的配置文件（都是「美化」相关的配置，不含任何功能行为开关之外的敏感项）。 */
    private val legacyAllowed: Set<String> = setOf(
        PREFS_BUBBLE,
        PREFS_MESSAGE_TEXT_COLOR,
        PREFS_HOME_TEXT_COLOR,
        PREFS_FOOTER,
        PREFS_TOPBAR,
        PREFS_TOOLBAR,
        PREFS_HOME_LIST,
        PREFS_HOME_MENU,
        PREFS_BOTTOM_BAR,
        PREFS_CHAT_TIME
    )

    fun isManaged(prefsName: String): Boolean =
        table.containsKey(prefsName) || legacyAllowed.contains(prefsName)

    fun binding(prefsName: String, key: String): Binding? = table[prefsName]?.get(key)

    fun bindingKeys(prefsName: String): Set<String> = table[prefsName]?.keys ?: emptySet()

    fun allowsLegacy(prefsName: String): Boolean = legacyAllowed.contains(prefsName)
}

internal fun HchatTokenValue.toLegacyValue(): HchatLegacyValue = when (this) {
    is HchatTokenValue.ColorValue -> HchatLegacyValue.Text(formatHchatHexColor(argb))
    is HchatTokenValue.NumberValue -> HchatLegacyValue.Num(value.toInt())
    is HchatTokenValue.FlagValue -> HchatLegacyValue.Flag(value)
}