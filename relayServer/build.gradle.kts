plugins {
    alias(libs.plugins.kotlinJvm)
    application
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.sqlite.jdbc)
}

application {
    mainClass.set("app.yearbook.relay.RelayServerKt")
    applicationDefaultJvmArgs = listOf("-XX:+UseSerialGC", "-Xmx128m")
}
