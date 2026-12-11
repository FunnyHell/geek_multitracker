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
        compilations.getByName("main").cinterops.create("sqlite3") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/sqlite3.def"))
            includeDirs(sqliteSrc)
            extraOpts("-libraryPath", sqliteOut.get().asFile.absolutePath)
        }
        binaries.all { linkerOpts("-Wl,--subsystem,windows", "-lpsapi", "-lcrypt32", "-lshell32", "-ladvapi32", "-luser32", "-lgdi32") }
    }
    linuxX64 {
        setupDaemon("dbus")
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
