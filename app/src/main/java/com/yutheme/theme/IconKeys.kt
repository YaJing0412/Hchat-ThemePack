package com.yutheme.theme

/**
 * 首页「+」下拉菜单 与 通讯录/发现/我 页面列表图标的 key 规范化与文案映射。
 *
 * 与 [PanelKeys] 同一套约定：
 *  - 按「可见标签文案」匹配，不依赖位置/资源 id（微信改版顺序也不易错位）；
 *  - 精确匹配优先，其次长关键词包含匹配；英文/下划线变体统一改写为 camelCase 规范 key。
 */
object IconKeys {
    /** 首页右上角「+」菜单项。 */
    private val MENU_RULES: List<Pair<String, String>> = listOf(
        "发起群聊" to "groupChat", "发起群組" to "groupChat", "new chat" to "groupChat", "group chat" to "groupChat",
        "添加朋友" to "addFriend", "add contacts" to "addFriend", "add friend" to "addFriend",
        "扫一扫" to "scan", "scan" to "scan",
        "收付款" to "pay", "money" to "pay",
        "帮助与反馈" to "feedback", "feedback" to "feedback"
    )

    /** 通讯录 / 发现 / 我 页面列表项。 */
    private val PAGE_RULES: List<Pair<String, String>> = listOf(
        // 通讯录
        "新的朋友" to "newFriends", "仅聊天的朋友" to "chatOnly", "群聊" to "groupChat",
        "标签" to "tags", "公众号" to "official", "服务号" to "service",
        "企业微信联系人" to "wecomContacts", "企业微信通知" to "wecomNotify",
        // 发现 / 我（共用「朋友圈」）
        "朋友圈" to "moments", "视频号" to "channels", "直播" to "live", "扫一扫" to "scan",
        "听一听" to "listen", "看一看" to "look", "搜一搜" to "search",
        "附近的人" to "nearby", "附近" to "nearby", "游戏" to "games", "小程序" to "miniPrograms",
        // 我
        "服务" to "services", "收藏" to "favorites", "作品" to "works",
        "小店与卡包" to "cards", "卡包" to "cards", "表情" to "stickers", "设置" to "settings"
    )

    /** 英文别名/文件名词干 → 规范 key（用于 assets/icons/page_<key>.png 与 pageIcons 的 key）。 */
    private val CANON: Map<String, String> = buildMap {
        val keys = (PAGE_RULES + MENU_RULES).map { it.second }.distinct()
        for (k in keys) {
            put(compact(k), k)
        }
        // 额外常见写法
        put("chatroom", "groupChat"); put("group", "groupChat")
        put("findermoments", "moments")
        put("finder", "channels"); put("shipinhao", "channels")
        put("peopleNearby".lowercase(), "nearby")
        put("miniprogram", "miniPrograms"); put("miniapp", "miniPrograms")
        put("favorite", "favorites"); put("fav", "favorites"); put("favourites", "favorites")
        put("emoji", "stickers"); put("emotion", "stickers")
        put("setting", "settings")
        put("wallet", "cards"); put("shop", "cards"); put("cardbag", "cards")
        put("channelsworks", "works")
        put("addfriends", "addFriend"); put("addcontact", "addFriend"); put("addcontacts", "addFriend")
        put("money", "pay"); put("payment", "pay")
        // 文件名词干别名（assets/icons/page_contact_*.png）
        put("contactnewfriends", "newFriends"); put("contactchatonly", "chatOnly")
        put("contactgroupchat", "groupChat"); put("contacttags", "tags")
        put("contactofficial", "official"); put("contactservice", "service")
        put("contactwecomcontacts", "wecomContacts"); put("contactwecomnotify", "wecomNotify")
    }

    private fun compact(raw: String): String =
        raw.trim().lowercase().replace("_", "").replace("-", "").replace(" ", "")

    /** 规范 key：已知别名返回 camelCase key；未知则原样返回去空白串。 */
    fun canonical(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val c = compact(t)
        CANON[c]?.let { return it }
        // 已是 camelCase（如 newFriends）→ 通过 compact 查表命中；未命中时保留原文
        return t
    }

    private fun match(rules: List<Pair<String, String>>, label: String): String? {
        val t = label.trim().replace("\u200b", "").replace("\ufeff", "")
        if (t.isEmpty()) return null
        for ((kw, key) in rules) {
            if (t.equals(kw, ignoreCase = true)) return key
        }
        // 长关键词优先，避免「服务号」命中「服务」
        for ((kw, key) in rules.sortedByDescending { it.first.length }) {
            if (t.contains(kw, ignoreCase = true)) return key
        }
        return null
    }

    fun pageKeyForLabel(label: String): String? = match(PAGE_RULES, label)

    fun menuKeyForLabel(label: String): String? = match(MENU_RULES, label)
}
