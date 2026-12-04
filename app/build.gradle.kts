plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.xbg.chamelcon"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.xbg.chamelcon"
        minSdk = 26
        targetSdk = 35
        versionCode = 39
        versionName = "0.23.0"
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
    implementation("io.github.thibaultbee.srtdroid:srtdroid-core:1.9.5")
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    testImplementation("junit:junit:4.13.2")
    // the real org.json for unit tests (android.jar has only stubs)
    testImplementation("org.json:json:20240303")
}
