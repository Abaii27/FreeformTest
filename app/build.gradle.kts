plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.example.freeformtest"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.freeformtest"
        minSdk = 31
        targetSdk = 33
        versionCode = 37
        versionName = "2.0"
    }
    buildFeatures {
        aidl = true
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
