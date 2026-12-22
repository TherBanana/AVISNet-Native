import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Android: questo modulo non usa l'SDK (vedi piano 2026-12-19-data-layer.md): nessun Android Gradle
// Plugin, nessun `android.*`. Tutto cio' che e' Android e' del modulo :app.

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

// Android phase note: this module uses java.time, which needs minSdk >= 26 or core library
// desugaring in the consuming Android module (same as :core:protocol).

dependencies {
    // The protocol types appear in the public signatures of this module, hence `api`.
    api(project(":core:protocol"))

    // Never in a public type: OkHttp stays an implementation detail of OkHttpHttpPort.
    implementation(libs.okhttp)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver3)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // Le guardie di TestHygieneTest leggono i sorgenti (anche i commenti, che non cambiano il bytecode):
    // senza questi input Gradle darebbe UP-TO-DATE/FROM-CACHE dopo una modifica di soli commenti.
    inputs.dir("src/main/kotlin").withPropertyName("hygieneMainSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/test/kotlin").withPropertyName("hygieneTestSources").withPathSensitivity(PathSensitivity.RELATIVE)
    useJUnitPlatform()
    // Fuso del JVM dei test FISSO e diverso da Roma: "oggi" del calendario e' la data a Roma (DataDefaults.SERVER_ZONE), e una
    // regressione che usasse il fuso del dispositivo resterebbe invisibile su un PC o una CI in Europe/Rome (review Task 8, M5).
    systemProperty("user.timezone", "UTC")
    // Un blocco non deve fermare la build: una regressione che appende (un lock non rilasciato, una chiamata non
    // cancellabile) fa FALLIRE il task invece di restare appesa. La suite vera dura pochi secondi.
    timeout.set(Duration.ofMinutes(10))
}
