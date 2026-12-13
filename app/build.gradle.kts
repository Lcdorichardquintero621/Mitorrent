plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.mitorrent"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.mitorrent"
        minSdk = 24
        targetSdk = 35
        versionCode = 5
        versionName = "1.4"
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies {
    val jl = "2.0.12.7"
    implementation("com.frostwire:jlibtorrent:$jl")
    implementation("com.frostwire:jlibtorrent-android-arm64:$jl")
    implementation("com.frostwire:jlibtorrent-android-arm:$jl")
    implementation("com.frostwire:jlibtorrent-android-x86_64:$jl")
    implementation("com.frostwire:jlibtorrent-android-x86:$jl")

    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")
}
