plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun stringConfig(name: String): String {
    val value = providers.gradleProperty(name).orNull.orEmpty()
    require(value.none { it == '"' || it == '\\' || it.isISOControl() }) { "Invalid " + name }
    return "\"" + value + "\""
}

android {
    namespace = "kr.chatbrief.mobile"
    compileSdk = 36
    defaultConfig {
        applicationId = "kr.chatbrief.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 15
        versionName = "0.5.10"
        testInstrumentationRunner = "kr.chatbrief.mobile.CaptureVerification"
        buildConfigField("String", "BROKER_ORIGIN", stringConfig("chatbriefBrokerOrigin"))
    }
    androidResources { noCompress += "onnx" }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
    testImplementation("org.json:json:20180813")
    testRuntimeOnly("com.microsoft.onnxruntime:onnxruntime:1.28.0")
    testImplementation("junit:junit:4.13.2")
}
