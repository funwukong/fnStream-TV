plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.fnstream.mobile"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.fnstream.mobile.tv"
        // TV 盒子只打包 arm64-v8a + armeabi-v7a（IJK/MPV 原生库双 ABI，
        // 不带 x86/x86_64 控制包体积）
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        minSdk = 26
        targetSdk = 35
        versionCode = 100
        versionName = "1.0.0"
        buildConfigField("boolean", "IS_TV", "true")
    }

    signingConfigs {
        // 固定 QA 签名：后续 QA 包同签名可覆盖升级保留数据。
        // 0.1.0 首包签名密钥不在本机，装 0.1.1 前需先卸载 0.1.0（未登录成功，无数据损失）。
        getByName("debug") {
            storeFile = file("../qa-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // 固定正式签名（2026-12-29 起全线统一）：CI 从 GitHub Secrets
        // 解码 keystore 并以环境变量注入；本地可同样设环境变量复现。
        // 密钥不入仓。证书 SHA-256:
        // 083c1d4e3ddb2682e70162a34c4e6675156220514a2b04488eef3e5eff954611
        create("release") {
            val ksPath = System.getenv("FNSTREAM_KEYSTORE_FILE")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("FNSTREAM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FNSTREAM_KEY_ALIAS") ?: "fnstream"
                keyPassword = System.getenv("FNSTREAM_KEY_PASSWORD")
            }
        }
    }

    flavorDimensions += "form"
    productFlavors {
        create("tv") {
            dimension = "form"
            buildConfigField("boolean", "IS_TV", "true")
        }
    }
    buildTypes {
        debug {
            // QA/验证包并行包名：不覆盖未来正式版，也不覆盖任何现有 App。
            applicationIdSuffix = ".qa"
            versionNameSuffix = "-qa"
        }
        release {
            // 优先固定正式签名（环境变量注入，CI Secrets）；
            // 无环境变量时回退本地 qa-debug.keystore；都没有则未签名。
            if (!System.getenv("FNSTREAM_KEYSTORE_FILE").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            } else if (file("../qa-debug.keystore").exists()) {
                signingConfig = signingConfigs.getByName("debug")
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
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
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
