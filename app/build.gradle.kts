plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

/** The deployed backend (CoinGecko proxy). Release builds always use it. */
val productionApiBaseUrl = "https://tailguard-api.vercel.app"

/**
 * Opt-in for local testing only: `-Ptailguard.apiBaseUrl=http://10.0.2.2:3300` points a DEBUG build at the
 * local `server/` dev server (10.0.2.2 is the host PC as seen from the emulator). Release builds ignore it.
 */
val debugApiBaseUrl: String = providers.gradleProperty("tailguard.apiBaseUrl").orNull
    ?.trim()?.trimEnd('/')
    ?.also { require(Regex("^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?$").matches(it)) { "tailguard.apiBaseUrl must look like http://10.0.2.2:3300" } }
    ?: productionApiBaseUrl

android {
    namespace = "app.tailguard"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.tailguard"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "API_BASE_URL", "\"$productionApiBaseUrl\"")
    }

    buildTypes {
        debug {
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.multimult)
    implementation(libs.okhttp)
    implementation(libs.seeker.connect)
    implementation(libs.seeker.connect.compose)
    // QR decoding (camera frames and imported images); pure Java, no Play services.
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
