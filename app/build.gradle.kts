plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pierre.lapse"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pierre.lapse"
        minSdk = 29
        targetSdk = 34
        versionCode = 7
        versionName = "1.6.0"
    }

    // A fixed key, so every build can install over the previous one without wiping your sessions.
    signingConfigs {
        create("lapse") {
            storeFile = file("lapse.keystore")
            storePassword = "lapselapse"
            keyAlias = "lapse"
            keyPassword = "lapselapse"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("lapse")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("lapse")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    val cameraX = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraX")
    implementation("androidx.camera:camera-camera2:$cameraX")
    implementation("androidx.camera:camera-lifecycle:$cameraX")
    implementation("androidx.camera:camera-view:$cameraX")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Google's sign-in, only for "Find each other through Google Drive". 21.2.0 fits this Kotlin and compileSdk 34.
    implementation("com.google.android.gms:play-services-auth:21.2.0")

    // Only for the tests in app/src/test (gradle :app:testDebugUnitTest). Not part of the app.
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:1.9.24")
    // Android's own org.json is not available in plain unit tests.
    testImplementation("org.json:json:20240303")
}
