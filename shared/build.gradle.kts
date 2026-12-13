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
    mingwX64 {
        // Нативным тестам нужна та же SQLite, что собирается для демона.
        binaries.getTest("DEBUG").linkerOpts("-L" + rootProject.file("desktopDaemon/build/sqlite/mingwX64").absolutePath)
    }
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

// Встроенные Client ID (Spotify / MAL / IGDB): регистрируются один раз владельцем сборки и вшиваются в приложение,
// чтобы пользователю оставалось только нажать «Войти». Источник — local.properties (не в git) или переменные окружения.
val builtInKeysDir = layout.buildDirectory.dir("generated/builtInKeys/commonMain/kotlin")
val localProps = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orElse("")
fun builtInKey(prop: String, env: String) = localProps.map { text ->
    text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$prop=") }?.substringAfter('=')?.trim().orEmpty()
}.zip(providers.environmentVariable(env).orElse("")) { fromFile, fromEnv -> fromFile.ifBlank { fromEnv } }

val generateBuiltInKeys by tasks.registering {
    val spotify = builtInKey("yearbook.spotify.clientId", "YEARBOOK_SPOTIFY_CLIENT_ID")
    val mal = builtInKey("yearbook.mal.clientId", "YEARBOOK_MAL_CLIENT_ID")
    val igdb = builtInKey("yearbook.igdb.clientId", "YEARBOOK_IGDB_CLIENT_ID")
    val tmdb = builtInKey("yearbook.tmdb.apiKey", "YEARBOOK_TMDB_API_KEY")
    val rawg = builtInKey("yearbook.rawg.apiKey", "YEARBOOK_RAWG_API_KEY")
    // Версия сборки — для проверки обновлений; без параметра (сборка для разработки) её нет.
    val version = providers.gradleProperty("yearbook.versionName").orElse("")
    inputs.property("version", version)
    inputs.property("tmdb", tmdb)
    inputs.property("rawg", rawg)
    inputs.property("spotify", spotify)
    inputs.property("mal", mal)
    inputs.property("igdb", igdb)
    val out = builtInKeysDir
    outputs.dir(out)
    doLast {
        fun lit(v: String) = if (v.isBlank()) "null" else "\"" + v.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' } + "\""
        val file = out.get().asFile.resolve("app/yearbook/BuiltInKeys.kt")
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package app.yearbook
            |
            |/**
            | * Сгенерировано из local.properties / окружения. Client ID (PKCE) публичны; ключи TMDB/RAWG вшиваются
            | * сознательно — приложение для узкого круга, у бесплатных ключей щедрые лимиты. Позже их заменит сервер (KeyProvider).
            | */
            |object BuiltInKeys {
            |    val spotifyClientId: String? = ${lit(spotify.get())}
            |    val malClientId: String? = ${lit(mal.get())}
            |    val igdbClientId: String? = ${lit(igdb.get())}
            |    val tmdbApiKey: String? = ${lit(tmdb.get())}
            |    val rawgApiKey: String? = ${lit(rawg.get())}
            |    val appVersion: String? = ${lit(version.get())}
            |}
            |""".trimMargin(),
        )
    }
}
kotlin.sourceSets.commonMain { kotlin.srcDir(generateBuiltInKeys) }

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

tasks.matching { it.name == "linkDebugTestMingwX64" }.configureEach { dependsOn(":desktopDaemon:buildSqliteMingwX64") }
