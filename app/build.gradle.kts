import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // Firebase config from app/google-services.json (gitignored; CI writes it from the GOOGLE_SERVICES_JSON secret).
    alias(libs.plugins.google.services)
}

// Release version: CI passes the tag (-PsonaVersion=1.2.3 for v1.2.3). versionCode is derived from it so it always
// grows with the semantic version: 1.2.3 -> 10203.
val appVersionName = (findProperty("sonaVersion") as String?)?.removePrefix("v") ?: "0.0.0-dev"
val appVersionCode = appVersionName.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
    .let { (it.getOrElse(0) { 0 } * 10_000 + it.getOrElse(1) { 0 } * 100 + it.getOrElse(2) { 0 }).coerceAtLeast(1) }

// Release signing: from keystore.properties (gitignored, local) or from environment variables (CI secrets).
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? = keystoreProps.getProperty(key) ?: System.getenv(env)

android {
    namespace = "com.bortho.sona"
    // Same NDK as the native modules: the app module strips the native libraries with it. Without an explicit
    // version AGP uses its default NDK, and when that isn't installed (e.g. on CI) it silently packages the
    // libraries unstripped (52 MB APK instead of ~12 MB).
    ndkVersion = "29.0.14206865"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.bortho.sona"
        // Personal devices are all recent (Android 16+)
        minSdk = 36
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            val storePath = signingValue("storeFile", "SONA_KEYSTORE_FILE")
            if (storePath != null) {
                storeFile = rootProject.file(storePath)
                storePassword = signingValue("storePassword", "SONA_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "SONA_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "SONA_KEY_PASSWORD")
                storeType = signingValue("storeType", "SONA_KEYSTORE_TYPE") ?: "PKCS12"
            }
        }
    }


    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            // Unsigned (and so not installable) when no keystore is configured: better than silently debug-signing.
            if (signingConfigs.getByName("release").storeFile != null) signingConfig = signingConfigs.getByName("release")
            // R8 full mode on everything (code shrinking + obfuscation + optimisation + resource shrinking).
            optimization {
                enable = true
            }
            isDebuggable = false
            ndk.debugSymbolLevel = "NONE"
            // Real devices only: drop the emulator ABI from the release APK.
            ndk.abiFilters += "arm64-v8a"
        }
    }

    androidResources {
        localeFilters += listOf("it")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":audioengine"))
    implementation(project(":processing"))
    implementation(project(":analysis"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.reorderable)

    // Account and cloud sync: Firebase Auth (Google via Credential Manager), Firestore, Cloud Storage.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.storage)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.jdbc)
}
