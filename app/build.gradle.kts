import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.night-stars-1.zygoteloader") version "1.2.0"
}

zygisk {
    packages("com.ss.android.ugc.aweme")
    id = "framevista"
    name = "帧境"
    author = "帧境"
    description = "抖音界面与播放设置，支持 LSPosed 和 Zygisk"
    entrypoint = "io.github.framevista.module.hook.FrameVistaZygiskEntry"
    archiveName = "FrameVista-Zygisk"
    includeModuleApk = true
}

val signingFile = providers.environmentVariable("FRAMEVISTA_SIGNING_PROPERTIES")
    .map { file(it) }
    .getOrElse(File(System.getProperty("user.home"), ".android/framevista-signing/signing.properties"))
val releaseSigning = signingFile.takeIf { it.isFile }?.let { propertiesFile ->
    Properties().apply { propertiesFile.inputStream().use { load(it) } }
}

android {
    namespace = "io.github.framevista.module"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.framevista.module"
        minSdk = 28
        targetSdk = 36
        versionCode = 47
        versionName = "0.2.32"
    }

    buildTypes.named("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    if (releaseSigning != null) {
        signingConfigs.create("frameVistaRelease") {
            fun required(key: String) = releaseSigning.getProperty(key)?.takeIf { it.isNotBlank() }
                ?: error("Missing $key in ${signingFile.name}")

            storeFile = signingFile.parentFile.resolve(required("storeFile"))
            storeType = "PKCS12"
            storePassword = required("storePassword")
            keyAlias = required("keyAlias")
            keyPassword = releaseSigning.getProperty("keyPassword", storePassword)
        }
        buildTypes.named("release") {
            signingConfig = signingConfigs.getByName("frameVistaRelease")
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    androidResources {
        additionalParameters += listOf("--allow-reserved-package-id", "--package-id", "0x16")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    implementation("io.github.night-stars-1:hookbridge:1.1.0")
    implementation("io.github.night-stars-1:hookbridge-activity:1.1.0")
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("org.luckypray:dexkit:2.0.7")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:0.9.5-rc05")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc05")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc05")
}
