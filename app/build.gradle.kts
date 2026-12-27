plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
android {
    namespace = "app.funke"
    compileSdk = 35
    defaultConfig { applicationId = "app.funke"; minSdk = 26; targetSdk = 35; versionCode = 22; versionName = "0.22" }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation("org.matrix.rustcomponents:crypto-android:26.12.17")
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    implementation("io.getstream:stream-webrtc-android:1.3.8")
    implementation("androidx.emoji2:emoji2-emojipicker:1.5.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
}
