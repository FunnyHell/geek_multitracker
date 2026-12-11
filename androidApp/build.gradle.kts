import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        optIn.add("kotlin.time.ExperimentalTime")
    }
}

// Подпись релиза своим ключом (keystore/ и пароль в local.properties, оба вне git): APK одной подписи
// ставится поверх старого, и данные, токены и настройки на телефоне сохраняются.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.yearbook.android"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "app.yearbook"
        minSdk = 30
        targetSdk = 37
        // CI передаёт номер сборки и версию из тега (-Pyearbook.versionCode=… -Pyearbook.versionName=…).
        versionCode = providers.gradleProperty("yearbook.versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("yearbook.versionName").orNull ?: "1.0.0"
    }
    val releaseStore = localProps.getProperty("yearbook.signing.storeFile")?.let { rootProject.file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (releaseStore != null) create("release") {
            storeFile = releaseStore
            storePassword = localProps.getProperty("yearbook.signing.password")
            keyAlias = localProps.getProperty("yearbook.signing.alias") ?: "yearbook"
            keyPassword = localProps.getProperty("yearbook.signing.password")
        }
    }
    buildTypes {
        release {
            if (releaseStore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1,INDEX.LIST,io.netty.versions.properties}" }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":composeApp"))
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.kotlinx.coroutines.android)
}
