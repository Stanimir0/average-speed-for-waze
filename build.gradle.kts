plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}

// Optional: put build outputs elsewhere (useful on Windows when the project path is very long).
providers.gradleProperty("ascBuildRoot").orNull?.let { root ->
    allprojects { layout.buildDirectory.set(file("$root/${if (this == rootProject) "root" else name}")) }
}
