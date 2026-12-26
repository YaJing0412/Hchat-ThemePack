package com.yutheme.core

/** View tag keys：使用高位固定常量，避免与微信自身的 R.id 冲突。 */
object Tags {
    const val STATE_BACKUP = 0x7E010001
    const val BACKGROUND_VIEW = 0x7E010002
    const val FLOATING_BAR = 0x7E010003
    const val FLOATING_BAR_BINDING = 0x7E010004
    const val TEXT_ORIGINAL_COLOR = 0x7E010005
    const val LIST_CLEANED = 0x7E010006
    const val STYLE_KEY = 0x7E010007
    const val DECOR_GUARDED = 0x7E010008
    const val HIERARCHY_WATCHED = 0x7E010009
    const val ORIG_PAINTS = 0x7E01000A
    const val ORIG_DIVIDER = 0x7E01000B
    const val BUBBLE_VIEW = 0x7E01000C
    const val BUBBLE_WATCHED = 0x7E01000D
    /** 加号面板每个图标位（tile）上记录的 icon key（规范 key 或数字下标）。 */
    const val APP_PANEL_ITEM = 0x7E01000E
    /** 加号面板图标位内部的原生 glyph（WeImageView）着色状态：tint:<hex> / img。 */
    const val APP_PANEL_GLYPH = 0x7E01000F
    /** 加号面板最近一次完成主题化的 session styleKey（日志去重/快速判断用）。 */
    const val APP_PANEL_STYLED = 0x7E010010
    /** 通讯录/发现/我 页面列表图标上记录的语义 key（IconKeys canonical）。 */
    const val PAGE_ICON_KEY = 0x7E010011
    /** 表情面板分类栏 Vector 图标上记录的着色态（IconTint）。 */
    const val EMOJI_ICON_TINT = 0x7E010012
    /** 表情面板最近一次完成主题化的 session styleKey（日志去重/换主题刷新用）。 */
    const val EMOJI_PANEL_STYLED = 0x7E010013
    /** 表情面板右下角删除键底片已换 EmojiDeleteBgDrawable 的标记。 */
    const val EMOJI_DELETE_BG = 0x7E010014
    /** 表情面板右下角删除键图标（WeImageView）上记录的着色值。 */
    const val EMOJI_DELETE_ICON = 0x7E010015
}
