plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.xbg.chameleonstream"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.xbg.chameleonstream"
        minSdk = 26
        targetSdk = 35
        versionCode = 19
        versionName = "0.10.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key for now (personal sideload use).
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    testImplementation("junit:junit:4.13.2")
}
