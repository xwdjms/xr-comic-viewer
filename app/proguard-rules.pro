# JM 阅览器 release 规则。当前 release 不开混淆（isMinifyEnabled = false），
# 保留此文件供后续开启 R8 时直接启用。

# kotlinx.serialization：保留 @Serializable 生成的序列化器
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.jmviewer.**$$serializer { *; }
-keepclassmembers class com.jmviewer.** { *** Companion; }
-keepclasseswithmembers class com.jmviewer.** { kotlinx.serialization.KSerializer serializer(...); }

# 反射用到的数据模型与网络层
-keep class com.jmviewer.data.** { *; }
-keep class com.jmviewer.net.** { *; }

# Spatial SDK / Compose 运行时
-keep class com.pico.spatial.** { *; }
-dontwarn com.pico.spatial.**

# TensorFlow Lite（JNI 入口）
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**

# Coil
-dontwarn coil.**
