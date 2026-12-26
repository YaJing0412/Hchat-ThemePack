package com.yutheme

import android.app.Application
import android.util.Log
import com.yutheme.core.ThemeEngine
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Yu-Theme LSPosed 入口（com.yutheme，全新最小模块，不再带旧 Hchat 任何功能/界面）。
 * 只做一件事：把主题层挂进微信主进程。
 */
class ThemeEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!lpparam.packageName.startsWith("com.tencent.mm")) return
        val proc = lpparam.processName
        if (!proc.isNullOrEmpty() && proc != lpparam.packageName) return
        try {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        try {
                            ThemeEngine.start(app, lpparam.classLoader)
                        } catch (t: Throwable) {
                            Log.e("YuTheme", "ThemeEngine.start failed", t)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Log.e("YuTheme", "hook Application.onCreate failed", t)
        }
    }
}
