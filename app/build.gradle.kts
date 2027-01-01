plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val geminiProxyUrl = providers.gradleProperty("GEMINI_PROXY_URL").orElse("").get()
val geminiProxyToken = providers.gradleProperty("GEMINI_PROXY_TOKEN").orElse("").get()
val safaSigningCertSha256 = providers.gradleProperty("SAFA_SIGNING_CERT_SHA256").orElse("").get()
val safaKeystorePath = providers.gradleProperty("SAFA_KEYSTORE_FILE").orElse("").get()
val safaKeystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD").orEmpty()
val safaKeyAlias = System.getenv("ANDROID_KEY_ALIAS").orEmpty()
val safaKeyPassword = System.getenv("ANDROID_KEY_PASSWORD").orEmpty()
fun quotedBuildConfig(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.safatv.offlinedub"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.safatv.offlinedub.newinstall"
        minSdk = 24
        targetSdk = 35
        versionCode = 115
        versionName = "0.8.109"
        buildConfigField("String", "GEMINI_PROXY_URL", quotedBuildConfig(geminiProxyUrl))
        buildConfigField("String", "GEMINI_PROXY_TOKEN", quotedBuildConfig(geminiProxyToken))
        buildConfigField("String", "SAFA_SIGNING_CERT_SHA256", quotedBuildConfig(safaSigningCertSha256))
    }
    signingConfigs {
        create("safaPersistent") {
            if (safaKeystorePath.isNotBlank()) {
                storeFile = file(safaKeystorePath)
                // Java 17 keytool creates PKCS12 keystores by default, even
                // when the filename ends in .jks. Declare the actual format.
                storeType = "PKCS12"
                storePassword = safaKeystorePassword
                keyAlias = safaKeyAlias
                keyPassword = safaKeyPassword
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (safaKeystorePath.isNotBlank()) {
                signingConfig = signingConfigs.getByName("safaPersistent")
            }
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // LAME MP3 encoder (GPL-3.0); used to create a real MP3 companion recording.
    implementation("com.github.naman14:TAndroidLame:1.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:common:18.11.0")
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.8")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
