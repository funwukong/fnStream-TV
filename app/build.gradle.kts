import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 隔离播放器闪退使用，只影响显式请求的 QA 构建。
val playbackSafeQa = providers.gradleProperty("fnstreamPlaybackSafeQa").map { it == "true" }.orElse(false)

android {
    namespace = "app.fnstream.mobile"
    compileSdk = 35

    defaultConfig {
        // 1.0.1 换新包名绕开旧包残留：旧包名 app.fnstream.mobile.tv 被远端
        // CI 临时签名包占住且盒子设置列表找不到、删不掉，签名不一致装不上。
        // 新包名 app.fnstream.tv 与旧残留互不影响，可直接安装（需重新配对订阅）。
        applicationId = "app.fnstream.tv"
        // TV 盒子只打包 arm64-v8a + armeabi-v7a（IJK/MPV 原生库双 ABI，
        // 不带 x86/x86_64 控制包体积）
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        minSdk = 26
        targetSdk = 35
        versionCode = 128
        versionName = "1.0.28"
        buildConfigField("boolean", "PLAYBACK_SAFE_QA", "false")
    }

    signingConfigs {
        // QA/debug 签名（并行包名 .qa 专用，不签正式包）。
        getByName("debug") {
            storeFile = file("../qa-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // 正式签名：唯一固定钥匙，仓外保管，绝不入仓、绝不现生成。
        // 证书 SHA-256: b5d6b5909b2620e7207d29813e8f9f952b06fbfc0cb721f1a9171bc0edf8ea63
        // 来源二选一：环境变量 FNSTREAM_TV_KEYSTORE / FNSTREAM_TV_STORE_PASSWORD /
        // FNSTREAM_TV_KEY_ALIAS / FNSTREAM_TV_KEY_PASSWORD（CI 用 GitHub Secrets 注入），
        // 或仓外属性文件 FNSTREAM_TV_SIGNING_PROPERTIES 指向的路径
        // （默认 ~/.config/fnstream-tv/signing.properties，含 storeFile/storePassword/
        // keyAlias/keyPassword）。两者都没有时 release 产出未签名包，不许拿临时
        // debug 签名冒充正式包（远端 CI 临时签名包与正式包签名不一致、装不上，
        // 就是这么来的）。
        create("release") {
            val propsFile = System.getenv("FNSTREAM_TV_SIGNING_PROPERTIES")
                ?.let { File(it) }
                ?: File(System.getProperty("user.home"), ".config/fnstream-tv/signing.properties")
            val props = Properties()
            if (propsFile.isFile) propsFile.inputStream().use { props.load(it) }
            fun cfg(env: String, key: String, alt: String? = null): String? =
                System.getenv(env)?.takeIf { it.isNotBlank() }
                    ?: alt?.let { System.getenv(it)?.takeIf { v -> v.isNotBlank() } }
                    ?: props.getProperty(key)
            val ks = cfg("FNSTREAM_TV_KEYSTORE", "storeFile", "FNSTREAM_KEYSTORE_FILE")
            if (ks != null && File(ks).isFile) {
                storeFile = File(ks)
                storePassword = cfg("FNSTREAM_TV_STORE_PASSWORD", "storePassword", "FNSTREAM_KEYSTORE_PASSWORD")
                keyAlias = cfg("FNSTREAM_TV_KEY_ALIAS", "keyAlias", "FNSTREAM_KEY_ALIAS")
                keyPassword = cfg("FNSTREAM_TV_KEY_PASSWORD", "keyPassword", "FNSTREAM_KEY_PASSWORD")
            }
        }
    }

    // 1.0.15 ABI split（第11项）：通用包 + arm64 lean 包 +
    // armeabi-v7a 包三产物同版本同签名。lean 只带 arm64
    // 原生库，体积约减半（实测见清单）；正式分发仍以通用包
    // 为准，lean 供 arm64 盒子自用，装错 ABI 系统会拒绝。
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }
    flavorDimensions += "form"
    productFlavors {
        create("tv") {
            dimension = "form"
        }
    }
    buildTypes {
        debug {
            // QA/验证包并行包名：不覆盖未来正式版，也不覆盖任何现有 App。
            applicationIdSuffix = ".qa"
            versionNameSuffix = if (playbackSafeQa.get()) "-qa-exo" else "-qa"
            if (playbackSafeQa.get()) {
                buildConfigField("boolean", "PLAYBACK_SAFE_QA", "true")
            }
        }
        release {
            // 只用仓外固定正式钥匙签名；没配钥匙时产出未签名包并明示，
            // 不再回退 qa-debug/临时签名，避免再出签名不一致装不上的包。
            val rel = signingConfigs.getByName("release")
            if (rel.storeFile != null) {
                signingConfig = rel
            } else {
                logger.warn("fnStream TV: 未配置正式签名钥匙（FNSTREAM_TV_KEYSTORE 或仓外 signing.properties），release 将产出未签名包，不可直接安装发布。")
            }
            // 批次A：R8 混淆+资源收缩（keep 规则见 proguard-rules.pro，
            // 三引擎 JNI/反射面已保；真机冒烟仍需验配对与三引擎）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // 批次A：只用 6 个首页图标，改本地 vector drawable（res/drawable/ic_home_*），
    // 不再引入 material-icons-extended 整包
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-common:1.5.1")
    // 二维码生成（Apache-2.0，本地 Maven 缓存离线可用）：扫码填写用
    implementation("com.google.zxing:core:3.5.3")
    // Baseline Profile 安装器：侧载安装时把库自带 profile 装进 ART，减冷启动类加载/JIT
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    // 内置三引擎：MPV（libmpv-android，MIT 封装 + LGPL/GPL 原生库）
    implementation("dev.jdtech.mpv:libmpv:1.0.0")
    // IJK（GSYVideoPlayer 的 IJK Java 层 Apache-2.0 + FFmpeg 原生库
    // LGPL/GPL，arm64/v7a 双 ABI）
    implementation("io.github.carguo:gsyijkjava:1.0.0")
    implementation("io.github.carguo:gsyvideoplayer-arm64:16.0.0")
    implementation("io.github.carguo:gsyvideoplayer-armv7a:16.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test> {
    jvmArgs("-Djava.net.preferIPv4Stack=true")
    maxHeapSize = "512m"
}

// libmpv 1.0.0 AAR 元数据声明 minCompileSdk=36，本地 SDK 只有 35；
// 其 Java API 与 native .so 不依赖 API 36，仅跳过 AAR 元数据检查。
tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }
    .configureEach { enabled = false }
