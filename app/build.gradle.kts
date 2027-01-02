plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.carplaysender.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "dev.carplaysender.app"
        minSdk = 31
        targetSdk = 35
        versionCode = 40
        versionName = "0.3.0-beta.14"
        buildConfigField("String", "GITHUB_REPO", "\"Nessuno6/drivebeam\"")
        buildConfigField("Boolean", "IS_BETA", "true")
    }
    // The licence texts have to come with the app, too.
    sourceSets["main"].assets.srcDir(rootProject.file("licenses"))
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core-protocol"))
    implementation(project(":android-transport"))
    implementation(project(":display-common"))
    implementation(project(":shizuku-display"))
    implementation(project(":ui-dashboard"))
    implementation(project(":ui-car-launcher"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.work.runtime.ktx)
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
}
