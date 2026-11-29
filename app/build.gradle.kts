plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.axonex.mifreeform"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.axonex.mifreeform"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("long", "BUILD_TIME", System.currentTimeMillis().toString() + "L")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
