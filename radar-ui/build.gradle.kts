// Copyright 2026, Midori contributors
// SPDX-License-Identifier: GPL-3.0

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "midori.radar.ui"
    buildToolsVersion = ProjectConfig.BUILD_TOOLS_VERSION
    compileSdk {
        version = release(ProjectConfig.TARGET_SDK) {
            minorApiLevel = ProjectConfig.TARGET_SDK_MINOR
        }
    }

    // Built-in Kotlin inherits this JVM target.
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(ProjectConfig.JVM_VERSION)
        targetCompatibility = JavaVersion.toVersion(ProjectConfig.JVM_VERSION)
    }

    defaultConfig {
        minSdk = ProjectConfig.MIN_SDK
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
}
