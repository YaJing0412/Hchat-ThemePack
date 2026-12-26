# 模块入口类由 xposed_init 引用，必须保留
-keep class com.yutheme.ThemeEntry { *; }
-keep class com.yutheme.bridge.ConfigReceiver { *; }
