package com.yutheme.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.yutheme.ui.ThemeStore

/**
 * 模块 App 进程里的广播应答器：回答微信进程 Hook 发来的配置/主题包查询。
 * 显式有序广播，无需申请任何权限。
 */
class ConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            BridgeProtocol.ACTION_QUERY_CONFIG -> {
                val bundle = Bundle().apply {
                    putBoolean(BridgeProtocol.EXTRA_ENABLED, ThemeStore.isEnabled(context))
                    putString(BridgeProtocol.EXTRA_THEME_ID, ThemeStore.selectedId(context))
                }
                setResultExtras(bundle)
            }
            BridgeProtocol.ACTION_QUERY_THEME -> {
                val id = intent.getStringExtra(BridgeProtocol.EXTRA_THEME_ID)
                val bytes = ThemeStore.readThemeBytes(context, id)
                val bundle = Bundle()
                if (bytes != null && bytes.isNotEmpty()) bundle.putByteArray(BridgeProtocol.EXTRA_ZIP, bytes)
                setResultExtras(bundle)
            }
        }
    }
}
