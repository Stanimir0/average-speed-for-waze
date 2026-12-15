plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.avgspeed.companion"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        // M Edition: a separate app that installs next to the standard one (com.avgspeed.companion).
        // The code package (namespace above) is unchanged; only the installed identity differs.
        applicationId = "com.avgspeed.companion.m"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.2.M"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Signing is deliberately not configured; see README "Release signing".
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
    }
    androidResources {
        @Suppress("UnstableApiUsage")
        localeFilters += listOf("en", "bg")
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Robolectric downloads Android jars under user.home; keep them with the build outputs.
                providers.gradleProperty("ascTestHome").orNull?.let {
                    test.systemProperty("user.home", it)
                }
                test.maxHeapSize = "1g"
            }
        }
    }
    lint {
        abortOnError = true
        // Newer library/SDK versions need compileSdk 36, which is not installed.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.material)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.play.services.location)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
