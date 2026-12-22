import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        // jvmTarget alone does not limit the visible JDK class library: the build JDK is newer
        // than 17, so a JDK 18+ only API would compile here and crash on Android. This restricts
        // symbol resolution to the JDK 17 API.
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Android phase note: this module uses java.time and java.util.Base64, which need
// minSdk >= 26 or core library desugaring in the consuming Android module.

dependencies {
    // Library only (JsonElement tree): no @Serializable, so no serialization compiler plugin.
    // The module exposes JsonElement in its public API, hence `api`.
    api(libs.kotlinx.serialization.json)

    // Declaring `suspend` functions needs only the Kotlin stdlib, so `api` is not required by the
    // signatures: it keeps the kotlinx-coroutines version aligned for the consuming modules (:data,
    // :app), which implement HttpPort and call the client from coroutines. This module itself uses
    // Mutex, so it needs the library anyway.
    api(libs.kotlinx.coroutines.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
