plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.alkaidlab.sunshine"
    compileSdk = 34
    ndkVersion = "27.2.12479018"
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true) &&
        file("D:/android-sdk-extra/ndk/27.2.12479018").exists()) {
        ndkPath = "D:/android-sdk-extra/ndk/27.2.12479018"
    }

    defaultConfig {
        applicationId = "com.alkaidlab.sunshine"
        minSdk = 29
        targetSdk = 34
        // Calendar name: vYYYY.MM.DD.N; the independent code increases with each release.
        versionCode = providers.gradleProperty("sunshineVersionCode").orNull?.toInt() ?: 20261062
        versionName = providers.gradleProperty("sunshineVersionName").orNull ?: "v2026.12.23.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a"))
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
        create("validation") {
            initWith(getByName("release"))
            if (providers.gradleProperty("cursorValidationIsolated").orNull == "true") applicationIdSuffix = ".cursorvalidation"
            matchingFallbacks += listOf("release")
        }
    }

    sourceSets.getByName("validation") {
        manifest.srcFile("src/debug/AndroidManifest.xml")
        java.srcDir("src/debug/java")
    }

    testOptions {
        unitTests {
            // 让 Robolectric 单测能读到 manifest / resources / assets
            isIncludeAndroidResources = true
            // JDK 17+ 跑 Robolectric 4.17 必需：开放 JDK 内部模块访问（robolectric.org/getting-started 官方要求）
            all {
                it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
            }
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
        aidl = true
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // Android extracts the compressed libraries during installation.
            useLegacyPackaging = true
            pickFirsts += "**/*.so"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Robolectric：在 JVM 上跑 Android 框架 API 相关的单测（如 EncoderCapabilities 的 MediaCodecList 枚举）
    testImplementation("org.robolectric:robolectric:4.17")
    // Core & Kotlin
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Jetpack Compose
    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")

    // HTTP Client (connecting to Sunshine REST API)
    // okhttp 4.12.1 blocklists the compromised CA certificates from CVE-2026-111943.
    implementation("com.squareup.okhttp3:okhttp:4.12.1")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.1")
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    implementation("com.google.code.gson:gson:2.10.1")

    // Embedded REST API Server on port 47990
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // mDNS service advertisement (_nvstream._tcp)
    implementation("org.jmdns:jmdns:3.5.8")

    // Shizuku for privileged input injection
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Debugging UI
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
