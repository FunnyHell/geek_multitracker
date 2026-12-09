import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.sqldelight)
}

kotlin {
    android {
        namespace = "app.yearbook.shared"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 30
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
        withHostTest {}
    }
    jvm("desktop") {
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }
    mingwX64()
    linuxX64()

    applyDefaultHierarchyTemplate()

    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.concurrent.atomics.ExperimentalAtomicApi")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
            api(libs.sqldelight.runtime)
            api(libs.sqldelight.coroutines)
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.client.websockets)
            implementation(libs.ktor.serialization.json)
            implementation(libs.ktor.network)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.websockets)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
        androidMain.dependencies {
            implementation(libs.sqldelight.android)
            implementation(libs.ktor.client.okhttp)
        }
        val desktopMain by getting {
            dependencies {
                implementation(libs.sqldelight.jvm)
                implementation(libs.ktor.client.okhttp)
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(libs.sqlite.jdbc)
            }
        }
        mingwMain.dependencies {
            implementation(libs.sqldelight.native)
            implementation(libs.ktor.client.winhttp)
        }
        linuxMain.dependencies {
            implementation(libs.sqldelight.native)
            implementation(libs.ktor.client.curl)
        }
    }
}

sqldelight {
    databases {
        create("YearbookDatabase") {
            packageName.set("app.yearbook.db")
            dialect(libs.sqldelight.dialect)
            verifyMigrations.set(true)
            schemaOutputDirectory.set(file("src/commonMain/sqldelight/databases"))
        }
    }
    linkSqlite.set(true)
}
