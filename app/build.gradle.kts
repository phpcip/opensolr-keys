import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val signingProperties = Properties().apply {
    val file = rootProject.file("signing.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    // a call newer than the phone it runs on stops the release
    lint { fatal += "NewApi" }

    namespace = "com.opensolr.keys"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.opensolr.keys"
        minSdk = 26
        targetSdk = 36
        versionCode = 44
        versionName = "1.5.2"
    }

    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            buildConfigField("boolean", "PLAY_BUILD", "false")
        }
        create("play") {
            dimension = "store"
            buildConfigField("boolean", "PLAY_BUILD", "true")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (!signingProperties.isEmpty) {
            create("release") {
                storeFile = file(signingProperties.getProperty("storeFile"))
                storePassword = signingProperties.getProperty("storePassword")
                keyAlias = signingProperties.getProperty("keyAlias")
                keyPassword = signingProperties.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        // test builds: no minification, signed with the same key so they install over the app without losing its data
        debug {
            if (!signingProperties.isEmpty) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (!signingProperties.isEmpty) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // the style the autofill services draw their suggestions in, for the keyboard's own bar
    implementation("androidx.autofill:autofill:1.1.0")
}
