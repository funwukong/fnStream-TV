# 批次A R8 keep 规则：只保 JNI/反射面，其余交给 R8 收缩。
# MPV（libmpv JNI 回调按类名/方法名找 Java 侧）
-keep class dev.jdtech.mpv.** { *; }
# IJK（GSY IJK Java 层 + FFmpeg JNI）
-keep class tv.danmaku.ijk.** { *; }
-keep class com.shuyu.gsyvideoplayer.** { *; }
# Media3：官方 consumer rules 已随 AAR 带入，这里只补渲染器反射构造面
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
# ZXing 二维码生成
-keep class com.google.zxing.** { *; }
# OkHttp/Coil 官方 consumer rules 已覆盖；保留注解与签名属性防泛型擦除问题
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*
-dontwarn okhttp3.**
-dontwarn okio.**
# 协程调试/栈恢复反射
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
