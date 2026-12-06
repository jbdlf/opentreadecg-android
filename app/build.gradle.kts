import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val externalSigningPropsFile = providers.environmentVariable("OPENTREADECG_SIGNING_PROPS")
    .map { file(it) }
    .orElse(file("${System.getProperty("user.home")}/.local/share/opentreadecg/signing.properties"))
    .get()

val externalDebugKeystore = file("${System.getProperty("user.home")}/.local/share/opentreadecg/debug.jks")

android {
    namespace = "org.opentreadecg.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.opentreadecg.app"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        getByName("debug") {
            if (externalSigningPropsFile.isFile) {
                val props = Properties().apply {
                    externalSigningPropsFile.inputStream().use { load(it) }
                }
                val ksPath = props.getProperty("storeFile")
                if (!ksPath.isNullOrBlank() && file(ksPath).isFile) {
                    storeFile = file(ksPath)
                    storePassword = props.getProperty("storePassword")
                    keyAlias = props.getProperty("keyAlias")
                    keyPassword = props.getProperty("keyPassword")
                }
            } else if (externalDebugKeystore.isFile) {
                storeFile = externalDebugKeystore
                storePassword = providers.environmentVariable("OPENTREADECG_DEBUG_STORE_PASS").orElse("opentreadecg-debug").get()
                keyAlias = providers.environmentVariable("OPENTREADECG_DEBUG_KEY_ALIAS").orElse("opentreadecg").get()
                keyPassword = providers.environmentVariable("OPENTREADECG_DEBUG_KEY_PASS").orElse("opentreadecg-debug").get()
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.documentfile)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.polar.ble.sdk)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
