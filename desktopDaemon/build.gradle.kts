import org.gradle.kotlin.dsl.support.serviceOf
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
}

// SQLite для Windows: амальгамация компилируется clang'ом из тулчейна Kotlin/Native в статическую библиотеку.
val sqliteSrc = project.file("src/nativeInterop/sqlite")
val sqliteOut = layout.buildDirectory.dir("sqlite/mingwX64")
val konanDeps = File(System.getenv("KONAN_DATA_DIR") ?: "${System.getProperty("user.home")}/.konan", "dependencies")
val buildSqliteMingwX64 by tasks.registering {
    description = "Компилирует sqlite3.c в libsqlite3.a для mingwX64"
    dependsOn("downloadKotlinNativeDistribution")
    inputs.file(sqliteSrc.resolve("sqlite3.c"))
    outputs.dir(sqliteOut)
    val src = sqliteSrc.resolve("sqlite3.c")
    val outDir = sqliteOut.get().asFile
    val deps = konanDeps
    val exec = project.serviceOf<org.gradle.process.ExecOperations>()
    doLast {
        fun dep(prefix: String) = deps.listFiles()?.filter { it.isDirectory && it.name.startsWith(prefix) }?.maxByOrNull { it.name }
            ?: error("Не найдена зависимость Kotlin/Native $prefix* в $deps")
        val llvm = dep("llvm-")
        val sysroot = dep("msys2-mingw-w64-x86_64")
        val exe = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        outDir.mkdirs()
        val obj = File(outDir, "sqlite3.o")
        exec.exec {
            commandLine(
                File(llvm, "bin/clang$exe").absolutePath, "-target", "x86_64-w64-mingw32", "--sysroot=${sysroot.absolutePath}",
                "-O2", "-DSQLITE_THREADSAFE=1", "-DSQLITE_DQS=0", "-DSQLITE_DEFAULT_WAL_SYNCHRONOUS=1",
                "-DSQLITE_OMIT_LOAD_EXTENSION", "-DSQLITE_OMIT_DEPRECATED", "-DSQLITE_USE_ALLOCA",
                "-c", src.absolutePath, "-o", obj.absolutePath,
            )
        }
        File(outDir, "libsqlite3.a").delete()
        exec.exec { commandLine(File(llvm, "bin/llvm-ar$exe").absolutePath, "rcs", File(outDir, "libsqlite3.a").absolutePath, obj.absolutePath) }
    }
}

// Ресурсы exe для Windows: значок и описание. По FileDescription «Диспетчер задач → Автозагрузка» подписывает
// программу «Yearbook», а не «yearbook-daemon.exe», и показывает значок.
val resOut = layout.buildDirectory.file("winres/yearbook-daemon.res.o")
val daemonVersion = providers.gradleProperty("yearbook.versionName").orElse("1.0.0").map { it.substringBefore('-') }
val compileWinResources by tasks.registering {
    description = "Собирает значок и VERSIONINFO демона (windres из тулчейна Kotlin/Native)"
    dependsOn("downloadKotlinNativeDistribution")
    val icon = rootProject.file("composeApp/icons/yearbook.ico")
    inputs.file(icon)
    inputs.property("version", daemonVersion)
    outputs.file(resOut)
    val deps = konanDeps
    val out = resOut.get().asFile
    val version = daemonVersion
    val exec = project.serviceOf<org.gradle.process.ExecOperations>()
    doLast {
        val sysroot = deps.listFiles()?.filter { it.isDirectory && it.name.startsWith("msys2-mingw-w64-x86_64") }?.maxByOrNull { it.name }
            ?: error("Не найден msys2-mingw-w64 в $deps")
        val v = (version.get().split('.').mapNotNull { it.toIntOrNull() } + listOf(0, 0, 0, 0)).take(4).joinToString(",")
        val vs = version.get()
        out.parentFile.mkdirs()
        // UTF-8 для системных вызовов без «W»: иначе kotlinx-io не открывает файлы, у которых в пути есть русские буквы
        // (папка программы, имя пользователя Windows). Работает с Windows 10 1903.
        val manifest = File(out.parentFile, "yearbook-daemon.manifest")
        manifest.writeText(
            """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
              <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3"><security><requestedPrivileges>
                <requestedExecutionLevel level="asInvoker" uiAccess="false"/>
              </requestedPrivileges></security></trustInfo>
              <application xmlns="urn:schemas-microsoft-com:asm.v3"><windowsSettings>
                <activeCodePage xmlns="http://schemas.microsoft.com/SMI/2019/WindowsSettings">UTF-8</activeCodePage>
              </windowsSettings></application>
            </assembly>
            """.trimIndent(),
        )
        val rc = File(out.parentFile, "yearbook-daemon.rc")
        rc.writeText(
            """
            1 ICON "${icon.absolutePath.replace("\\", "/")}"
            1 24 "${manifest.absolutePath.replace("\\", "/")}"
            1 VERSIONINFO
            FILEVERSION $v
            PRODUCTVERSION $v
            FILETYPE 1
            BEGIN
              BLOCK "StringFileInfo"
              BEGIN
                BLOCK "040904B0"
                BEGIN
                  VALUE "CompanyName", "Yearbook"
                  VALUE "FileDescription", "Yearbook"
                  VALUE "ProductName", "Yearbook"
                  VALUE "FileVersion", "$vs"
                  VALUE "ProductVersion", "$vs"
                  VALUE "OriginalFilename", "yearbook-daemon.exe"
                END
              END
              BLOCK "VarFileInfo"
              BEGIN
                VALUE "Translation", 0x409, 1200
              END
            END
            """.trimIndent(),
        )
        val exe = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        exec.exec { commandLine(File(sysroot, "bin/windres$exe").absolutePath, "-O", "coff", "-i", rc.absolutePath, "-o", out.absolutePath) }
    }
}

kotlin {
    val setupDaemon: KotlinNativeTarget.(String) -> Unit = { interop ->
        compilations.getByName("main").cinterops.create(interop) {
            definitionFile.set(project.file("src/nativeInterop/cinterop/$interop.def"))
        }
        binaries.executable {
            baseName = "yearbook-daemon"
            entryPoint = "app.yearbook.daemon.main"
        }
    }
    mingwX64 {
        setupDaemon("win32ext")
        compilations.getByName("main").cinterops.create("smtc") { definitionFile.set(project.file("src/nativeInterop/cinterop/smtc.def")) }
        compilations.getByName("main").cinterops.create("sqlite3") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/sqlite3.def"))
            includeDirs(sqliteSrc)
            extraOpts("-libraryPath", sqliteOut.get().asFile.absolutePath)
        }
        // Без этого смена версии или манифеста не пересобирала бы exe.
        binaries.all { linkTaskProvider.configure { inputs.file(resOut) } }
        binaries.all { linkerOpts("-Wl,--subsystem,windows", resOut.get().asFile.absolutePath, "-lpsapi", "-lcrypt32", "-lshell32", "-ladvapi32", "-luser32", "-lgdi32") }
    }
    linuxX64 {
        setupDaemon("dbus")
        compilations.getByName("main").cinterops.create("mpris") { definitionFile.set(project.file("src/nativeInterop/cinterop/mpris.def")) }
        // SQLite и D-Bus — системные (libsqlite3-dev, libdbus-1-dev при сборке; в рантайме есть в любом дистрибутиве).
        binaries.all { linkerOpts("-L/usr/lib/x86_64-linux-gnu", "-L/usr/lib64", "-ldbus-1", "-lsqlite3", "--allow-shlib-undefined") }
    }

    applyDefaultHierarchyTemplate()

    compilerOptions {
        optIn.add("kotlinx.cinterop.ExperimentalForeignApi")
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.experimental.ExperimentalNativeApi")
    }

    sourceSets {
        nativeMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
        }
    }
}

tasks.matching { it.name == "cinteropSqlite3MingwX64" }.configureEach { dependsOn(buildSqliteMingwX64) }
tasks.matching { it.name.startsWith("link") && it.name.endsWith("MingwX64") }.configureEach { dependsOn(compileWinResources) }
