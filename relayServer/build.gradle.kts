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
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bouncycastle)
}

application {
    mainClass.set("app.yearbook.relay.RelayServerKt")
    applicationDefaultJvmArgs = listOf("-XX:+UseSerialGC", "-Xmx128m")
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
}

tasks.test { useJUnitPlatform() }
