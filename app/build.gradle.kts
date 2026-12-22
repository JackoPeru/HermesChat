plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Versioni da CI/release (vedi .github/workflows/*.yml); fallback per build locali:
// tenere il passo del prossimo tag hermeschat-N (la CI calcola max(tag)+1 e vince
// sempre sugli env, qui serve solo a non buildare APK con versionCode 1).
val envVersionCode = System.getenv("HERMESCHAT_VERSION_CODE")?.toIntOrNull()
val envVersionName = System.getenv("HERMESCHAT_VERSION_NAME")
/**
 * Stesso algoritmo di release.yml ("Compute release version"): il tag hermeschat-N
 * è la fonte durevole, la build locale non deve mai inventarsi un numero fisso —
 * un hardcoded 148 fa buildare APK con un versionCode già pubblicato/vecchio, e
 * l'OTA rifiuta il downgrade in silenzio. Git assente o repo senza tag → 100.
 */
fun maxPublishedVersionCode(): Int = runCatching {
    val proc = ProcessBuilder("git", "tag", "-l", "hermeschat-*")
        .directory(rootDir)
        .redirectErrorStream(true)
        .start()
    val out = proc.inputStream.bufferedReader().readText()
    if (proc.waitFor() != 0) return@runCatching 100
    out.lines()
        .mapNotNull { line -> line.trim().removePrefix("hermeschat-").toIntOrNull() }
        .maxOrNull() ?: 100
}.getOrDefault(100)
// Con i tag già letti il locale calcola lo STESSO numero della CI (max+1); senza
// git il pavimento è 100 come nel workflow, mai un numero hardcoded già pubblicato.
val localVersionCode = (maxPublishedVersionCode().coerceAtLeast(100)) + 1
// Firma stabile condivisa da debug+release: l'updater in-app richiede che l'APK
// scaricato condivida il firmatario con quello installato.
val localKeystore = file(System.getProperty("user.home") + "/.hermes/keys/hermeschat.jks")
val localPassFile = file(System.getProperty("user.home") + "/.hermes/keys/hermeschat-keystore.pass")
val localSigning = localKeystore.isFile() && localPassFile.isFile()
val stableStoreFile = System.getenv("HERMESCHAT_KEYSTORE_PATH")
    ?: if (localSigning) localKeystore.path else null
val stableStorePassword = System.getenv("HERMESCHAT_KEYSTORE_PASSWORD")
    ?: if (localSigning) localPassFile.readText().trim() else null
val stableKeyAlias = System.getenv("HERMESCHAT_KEY_ALIAS")
    ?: if (localSigning) "hermeschat" else null
val stableKeyPassword = System.getenv("HERMESCHAT_KEY_PASSWORD")
    ?: stableStorePassword
val hasStableSigning = !stableStoreFile.isNullOrBlank() &&
    !stableStorePassword.isNullOrBlank() &&
    !stableKeyAlias.isNullOrBlank() &&
    !stableKeyPassword.isNullOrBlank()

android {
    namespace = "com.hermes.chat"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hermes.chat"
        minSdk = 28
        targetSdk = 36
        versionCode = envVersionCode ?: localVersionCode
        versionName = envVersionName ?: "0.1.0-gh$localVersionCode"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (hasStableSigning) {
            create("stable") {
                storeFile = file(stableStoreFile!!)
                storePassword = stableStorePassword
                keyAlias = stableKeyAlias
                keyPassword = stableKeyPassword
            }
        }
    }
    buildTypes {
        debug {
            if (hasStableSigning) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasStableSigning) {
                signingConfig = signingConfigs.getByName("stable")
            }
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
    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.firebase.messaging)
    // play-services-basement/base porta androidx.fragment 1.1.0, che androidx.activity
    // rifiuta (ActivityResult richiede >=1.3): alzarlo qui sblocca il merge.
    implementation(libs.androidx.fragment)
    implementation(libs.coil.compose)
    // Decodificatore animato (GIF/WebP animati via ImageDecoder, API 28+ = minSdk).
    implementation(libs.coil.gif)
    implementation(libs.backdrop)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    // Test-only (non finisce nell'APK): runner per il singolo instrumented test
    // sulla feature usb.host. Nessuna dipendenza runtime nuova per l'app.
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
