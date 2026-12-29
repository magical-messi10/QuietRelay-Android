plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.quietrelay.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.quietrelay.android"
        minSdk = 31
        targetSdk = 35
        versionCode = 44
        versionName = "1.4.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        getByName("debug") { applicationIdSuffix = ".localtest" }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures { compose = true; buildConfig = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = true; checkReleaseBuilds = true }
}
kotlin { jvmToolchain(17) }
dependencies {
    val mochiVersion = "0.7.0"
    implementation("io.github.feice11:mochi-compose:$mochiVersion") {
        // shapes-android also requests the multiplatform facade for the AndroidX UI already supplied by our BOM.
        exclude(group = "org.jetbrains.compose.ui", module = "ui")
    }
    implementation("io.github.feice11:mochi-nothing:$mochiVersion") { exclude(group = "org.jetbrains.compose.ui", module = "ui") }
    implementation("io.github.feice11:mochi-icons:$mochiVersion") { exclude(group = "org.jetbrains.compose.ui", module = "ui") }
    val bom = platform("androidx.compose:compose-bom:2026.02.00")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")

    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
