plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.carplaysender.transport"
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
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit4)
}
