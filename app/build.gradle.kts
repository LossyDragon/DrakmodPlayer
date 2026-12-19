import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.about.libraries)
    alias(libs.plugins.android.application)
    alias(libs.plugins.dependency.analysis)
    alias(libs.plugins.gradle.kotlinter)
    alias(libs.plugins.kotlin.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.stability.analyzer)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexplicit-backing-fields")
        jvmTarget.set(JvmTarget.fromTarget(libs.versions.java.get()))
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

aboutLibraries {
    collect {
        configPath = file("config")
    }
}

dependencyAnalysis {
    issues {
        onUnusedDependencies {
            exclude(
                "com.github.skydoves:compose-stability-runtime",
                "com.github.alorma.compose-settings:ui-tiles",
            )
        }
    }
}

android {
    namespace = "com.lossydragon.modplayer"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    defaultConfig {
        applicationId = "com.lossydragon.modplayer"

        /* https://apilevels.com/ */
        minSdk = 26
        targetSdk = 37

        versionCode = 24
        versionName = "1.1.0"

        //noinspection ChromeOsAbiSupport
        ndk.abiFilters += listOf("armeabi-v7a", "arm64-v8a")

        val apiKey = project.property("modArchiveApiKey") as String
        buildConfigField("String", "API_KEY", apiKey)
    }
    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("RELEASE_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isJniDebuggable = true
        }
        release {
            optimization {
                enable = false
            }
            if (System.getenv("RELEASE_KEYSTORE_PATH").isNullOrBlank().not()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        val java = libs.versions.java.get()
        sourceCompatibility = JavaVersion.toVersion(java)
        targetCompatibility = JavaVersion.toVersion(java)
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.useJUnitPlatform() }
    }
    splits {
        abi {
            // isEnable = true
            isUniversalApk = true
        }
    }
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    val koinBom = platform(libs.koin.bom)
    val renderer = project(":renderer")

    debugImplementation(libs.compose.ui.tooling)

    ksp(libs.room.compiler)

    implementation(composeBom)
    implementation(koinBom)
    implementation(renderer)

    implementation(libs.aboutlibraries.compose.m3)
    implementation(libs.androidx.car.app)
    implementation(libs.bundles.compose)
    implementation(libs.bundles.koin)
    implementation(libs.bundles.ktor)
    implementation(libs.bundles.media3)
    implementation(libs.bundles.nav3)
    implementation(libs.bundles.room)
    implementation(libs.bundles.serialization)
    implementation(libs.colorpicker.compose)
    implementation(libs.materialKolor)
    implementation(libs.paging.compose)
    implementation(libs.reorderable)
    implementation(libs.timber)

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(libs.junit.vintage.engine)
}
