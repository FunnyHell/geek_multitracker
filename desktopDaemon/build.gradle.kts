import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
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
        binaries.all { linkerOpts("-Wl,--subsystem,windows", "-lpsapi", "-lcrypt32", "-lshell32", "-ladvapi32", "-luser32") }
    }
    linuxX64 {
        setupDaemon("dbus")
        binaries.all { linkerOpts("-L/usr/lib/x86_64-linux-gnu", "-ldbus-1", "--allow-shlib-undefined") }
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
