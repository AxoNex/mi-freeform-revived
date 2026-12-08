import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing is read from keystore.properties (never committed) first and
// from the environment the CI workflow sets second. When neither is present the
// release build falls back to the debug key, so a fresh clone still produces an
// installable APK -- check the signer before publishing one.
val signing = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun signingValue(key: String, variable: String): String? =
    signing.getProperty(key) ?: System.getenv(variable)

val storePath = signingValue("storeFile", "MIFREEFORM_KEYSTORE")
val storeSecret = signingValue("storePassword", "MIFREEFORM_KEYSTORE_PASSWORD")
val keyName = signingValue("keyAlias", "MIFREEFORM_KEY_ALIAS")
val keySecret = signingValue("keyPassword", "MIFREEFORM_KEY_PASSWORD")
val hasReleaseKey = storePath != null && storeSecret != null && keyName != null &&
        keySecret != null && file(storePath).exists()

if (!hasReleaseKey) {
    logger.warn("Mi-FreeForm: no release keystore configured, release builds use the debug key")
}

android {
    namespace = "io.github.axonex.mifreeform"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.axonex.mifreeform"
        minSdk = 31
        targetSdk = 37
        // The only version pair of the project. Bump both when a release (or a
        // distinguishable build) is requested; see README.md, "Versioning".
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("long", "BUILD_TIME", System.currentTimeMillis().toString() + "L")
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(storePath!!)
                storePassword = storeSecret
                keyAlias = keyName
                keyPassword = keySecret
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs[if (hasReleaseKey) "release" else "debug"]
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            // libxposed metadata lives in META-INF/xposed and must survive packaging.
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
                "META-INF/*.version"
            )
        }
    }
}

dependencies {
    // Vendored libxposed API 102 (classes.jar extracted from api-102.0.0.aar).
    // compileOnly: the framework injects the API at runtime, it must not be packaged.
    compileOnly(files("libs/libxposed-api-102.0.0.jar"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
