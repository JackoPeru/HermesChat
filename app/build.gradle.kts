plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Versioni da CI/release (vedi .github/workflows/*.yml); fallback per build locali.
val envVersionCode = System.getenv("HERMESCHAT_VERSION_CODE")?.toIntOrNull()
val envVersionName = System.getenv("HERMESCHAT_VERSION_NAME")
// Firma stabile condivisa da debug+release: l'updater in-app richiede che l'APK
// scaricato condivida il firmatario con quello installato. Senza env (build
// locali) si usa la debug-key di default.
val stableStoreFile = System.getenv("HERMESCHAT_KEYSTORE_PATH")
val stableStorePassword = System.getenv("HERMESCHAT_KEYSTORE_PASSWORD")
val stableKeyAlias = System.getenv("HERMESCHAT_KEY_ALIAS")
val stableKeyPassword = System.getenv("HERMESCHAT_KEY_PASSWORD")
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
        versionCode = envVersionCode ?: 1
        versionName = envVersionName ?: "0.1.0"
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
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.coil.compose)
    testImplementation(libs.junit)
}
