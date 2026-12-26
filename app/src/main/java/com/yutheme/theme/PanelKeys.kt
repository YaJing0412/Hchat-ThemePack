package com.yutheme.theme

/**
 * 聊天「+」加号面板（AppPanel）图标 key 规范化与标签映射。
 *
 * 主题包与运行时的共同约定：
 *  - 规范 key：album / camera / videoCall / location / redPacket / gift / transfer / ask /
 *    favorite / cards / contactCard / voice / music / file / game / miniProgram / group
 *  - 数字 key（"0".."N"）作为按顺序的兜底；
 *  - 中文标签、英文名、下划线/连字符变体统一归一化为规范 key。
 */
object PanelKeys {
    private val ALIASES: Map<String, String> = mapOf(
        "album" to "album", "photo" to "album", "photos" to "album", "gallery" to "album",
        "相册" to "album", "照片" to "album",
        "camera" to "camera", "shoot" to "camera", "takephoto" to "camera", "拍摄" to "camera", "拍照" to "camera",
        "videocall" to "videoCall", "video" to "videoCall", "call" to "videoCall", "视频通话" to "videoCall",
        "location" to "location", "position" to "location", "map" to "location", "位置" to "location",
        "redpacket" to "redPacket", "hongbao" to "redPacket", "envelope" to "redPacket", "红包" to "redPacket",
        "gift" to "gift", "present" to "gift", "礼物" to "gift",
        "transfer" to "transfer", "pay" to "transfer", "转账" to "transfer",
        "ask" to "ask", "xiaowei" to "ask", "askxiaowei" to "ask", "aibot" to "ask", "问小微" to "ask", "小微" to "ask",
        "favorite" to "favorite", "favourite" to "favorite", "fav" to "favorite", "collect" to "favorite",
        "star" to "favorite", "收藏" to "favorite",
        "cards" to "cards", "coupon" to "cards", "卡券" to "cards",
        "contactcard" to "contactCard", "namecard" to "contactCard", "card" to "contactCard", "名片" to "contactCard",
        "voice" to "voice", "audio" to "voice", "语音" to "voice",
        "music" to "music", "音乐" to "music",
        "file" to "file", "文件" to "file",
        "game" to "game", "游戏" to "game",
        "miniprogram" to "miniProgram", "小程序" to "miniProgram",
        "group" to "group", "接龙" to "group", "群接龙" to "group"
    )

    /** 面板项标签（中文/英文）→ 规范 key；用于按文案而不是位置匹配图标，位置变化也不会错位。 */
    private val LABEL_RULES: List<Pair<String, String>> = listOf(
        "视频通话" to "videoCall", "问小微" to "ask", "小微" to "ask",
        "相册" to "album", "照片" to "album", "拍摄" to "camera", "拍照" to "camera",
        "位置" to "location", "红包" to "redPacket", "礼物" to "gift", "转账" to "transfer",
        "收藏" to "favorite", "卡券" to "cards", "名片" to "contactCard", "语音" to "voice",
        "音乐" to "music", "文件" to "file", "游戏" to "game", "小程序" to "miniProgram", "接龙" to "group",
        "video call" to "videoCall", "red packet" to "redPacket",
        "album" to "album", "camera" to "camera", "location" to "location", "gift" to "gift",
        "transfer" to "transfer", "favorite" to "favorite", "ask" to "ask"
    )

    fun normalize(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        if (t.all { it.isDigit() }) return t
        val compact = t.lowercase().replace("_", "").replace("-", "").replace(" ", "")
        return ALIASES[compact] ?: ALIASES[t] ?: ALIASES[t.lowercase()] ?: t
    }

    fun keyForLabel(label: String): String? {
        val t = label.trim()
        if (t.isEmpty()) return null
        for ((kw, key) in LABEL_RULES) {
            if (t.contains(kw, ignoreCase = true)) return key
        }
        return null
    }
}
