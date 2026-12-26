package com.yutheme.bridge

/** 模块 App 进程 与 微信进程内 Hook 之间通过「显式有序广播」通信（不依赖包可见性 / ContentProvider）。 */
object BridgeProtocol {
    const val MODULE_PACKAGE = "com.yutheme"
    const val RECEIVER_CLASS = "com.yutheme.bridge.ConfigReceiver"

    const val ACTION_QUERY_CONFIG = "com.yutheme.action.QUERY_CONFIG"
    const val ACTION_QUERY_THEME = "com.yutheme.action.QUERY_THEME"
    const val ACTION_CONFIG_CHANGED = "com.yutheme.action.CONFIG_CHANGED"

    const val EXTRA_ENABLED = "enabled"
    const val EXTRA_THEME_ID = "themeId"
    const val EXTRA_ZIP = "zip"

    const val BUILTIN_THEME_ID = "visionglass"
}
