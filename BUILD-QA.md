# fnStream-TV 源码快照

- 基线：`96dd5672ebe112d98b6f7557607a5b70e83147d6`，含本地直播优化及 EXO 排障版改动。
- 普通构建保留三引擎。显式启用 `fnstreamPlaybackSafeQa=true` 时，调试构建的直播和点播只走 EXO 并禁用隧道播放；它是排障构建，电视真机仍待验证。
- 源码快照不含 APK、构建缓存、`.git`、本机 SDK 配置或实际发布/QA 签名密钥。仓库原有测试用证书夹具仍在 `app/src/test/resources/`。

## 构建 EXO 排障版

需要 JDK 17、Android SDK Platform 35、已接受 SDK 许可，并配置 `ANDROID_HOME`（或在项目根目录创建 `local.properties` 设定 `sdk.dir`）。在解压后的 `fnStream-TV` 目录执行：

```bash
# 仅首次：为本地 QA 包创建测试签名，已有 qa-debug.keystore 时跳过。
keytool -genkeypair -keystore qa-debug.keystore -storepass android \
  -keypass android -alias androiddebugkey -keyalg EC -validity 10000 \
  -dname 'CN=fnStream TV local QA'

sh ./gradlew -PfnstreamPlaybackSafeQa=true :app:testTvDebugUnitTest :app:assembleTvDebug
```

输出目录为 `app/build/outputs/apk/tv/debug/`。包名为 `app.fnstream.tv.qa`。新生成的测试密钥与此前分发的 QA APK 签名不同，构建出的 APK 不能直接覆盖那份 APK。如需普通三引擎 QA 构建，去掉 `-PfnstreamPlaybackSafeQa=true`。

归档前 EXO 排障构建已通过 249 项 JVM 单测。
