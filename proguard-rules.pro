# Android 清单中声明的组件必须保留类名及生命周期方法
-keep class com.dsh.m3u8tool.MainActivity { *; }
-keep class com.dsh.m3u8tool.PlayerActivity { *; }

# 保留行号和源文件名，方便用 R8 mapping 还原崩溃堆栈
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
