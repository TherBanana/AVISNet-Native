plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Prenotazioni vere in debug e prova: spente. Si accendono a mano, per una singola build: -Pavis.bookingWrites=true
val bookingWrites = providers.gradleProperty("avis.bookingWrites").map { it == "true" }.getOrElse(false)

// Modifiche a scelte personali e disponibilita': come sopra, con -Pavis.choiceWrites=true
val choiceWrites = providers.gradleProperty("avis.choiceWrites").map { it == "true" }.getOrElse(false)

// Firma delle release: la chiave arriva dall'ambiente (workflow Release) e non sta nel repository. Senza, l'APK non e' firmato.
val releaseKeystore = providers.environmentVariable("AVIS_KEYSTORE_FILE").orNull

android {
    namespace = "dev.avisnet.next.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "dev.avisnet.next"
        minSdk = 26 // java.time senza desugaring
        targetSdk = 37
        // Solo per Android: cresce di uno a ogni release (non puo' scendere sotto 1046, il codice della 0.11.0).
        versionCode = 1047
        versionName = "0.12.0"
        // GATE DI RILASCIO (docs/build.md, A11): la versione dell'app ufficiale da cui e' ricostruito il protocollo, nella scala
        // di `appMinimumVersion` del tracker. Cambia solo dopo aver verificato il protocollo, non a ogni release.
        buildConfigField("int", "PROTOCOL_VERSION", "1046")
        buildConfigField("boolean", "BOOKING_WRITES", "$bookingWrites")
        buildConfigField("boolean", "CHOICE_WRITES", "$choiceWrites")
        buildConfigField("String", "TRACKER_URL", "\"https://support.caleidoscopio.it/tracker/AVISNetMobile.json\"")
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("AVIS_KEYSTORE_PASSWORD").get()
                keyAlias = "avisnet"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // La release distribuita prenota e modifica davvero; le proprieta' qui sopra valgono per debug e prova.
            buildConfigField("boolean", "BOOKING_WRITES", "true")
            buildConfigField("boolean", "CHOICE_WRITES", "true")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // La release provata sul telefono dell'utente: stesso R8, non debuggabile, ma firmata con la chiave di debug (si installa
        // sopra il debug senza perdere i dati) e con gli interruttori a mano come nel debug. Non si distribuisce.
        create("prova") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "BOOKING_WRITES", "$bookingWrites")
            buildConfigField("boolean", "CHOICE_WRITES", "$choiceWrites")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // SourceGuardTest legge i sorgenti: devono essere input del task.
            it.inputs.dir("src/main/kotlin").withPropertyName("guardSources").withPathSensitivity(PathSensitivity.RELATIVE)
            it.systemProperty("user.timezone", "UTC")
            it.maxHeapSize = "1536m"
            it.maxParallelForks = 2
        }
    }
}

dependencies {
    implementation(project(":data"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
