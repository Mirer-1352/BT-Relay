plugins { alias(libs.plugins.android.application) }

android {
    namespace = "com.blelay.probe"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.blelay.probe"
        minSdk = 37
        targetSdk = 37
        versionCode = 2
        versionName = "1.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
