import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
}

android {
    namespace = "com.yutheme"
    compileSdk = 37

    val autoVersionCode = System.getenv("YUTHEME_VERSION_CODE")?.toIntOrNull()
        ?: (System.getenv("HCAT_VERSION_CODE")?.toIntOrNull() ?: 1)
    val autoVersionName = System.getenv("YUTHEME_VERSION_NAME")?.takeIf { it.isNotBlank() }
        ?: System.getenv("HCAT_VERSION_NAME")?.takeIf { it.isNotBlank() }
        ?: "1.0.0"

    defaultConfig {
        applicationId = "com.yutheme"
        minSdk = 31
        targetSdk = 37
        versionCode = autoVersionCode
        versionName = autoVersionName
    }

    signingConfigs {
        // 固定调试签名：仓库内 signing/debug.p12，覆盖安装不换签名
        create("yuDebug") {
            storeFile = rootProject.file("signing/debug.p12")
            storePassword = "yutheme-debug-2026"
            keyAlias = "yutheme"
            keyPassword = "yutheme-debug-2026"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("yuDebug")
        }
        release {
            signingConfig = signingConfigs.getByName("yuDebug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/*.version"
            excludes += "kotlin/**"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    compileOnly("de.robv.android.xposed:api:82")
}
