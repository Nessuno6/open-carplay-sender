plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.carplaysender.display"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core-protocol"))
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
}
