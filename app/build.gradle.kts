plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.yuno.quota"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "io.yuno.quota"
        minSdk = 28
        targetSdk = 36
        versionCode = 5
        versionName = "1.0.0"
        testInstrumentationRunner = "io.yuno.quota.QuotaDeviceTests"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        create("preview") {
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            versionNameSuffix = "-preview"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc06")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.browser:browser:1.10.0")
    implementation("androidx.core:core:1.19.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

// Optional Windows distribution task. Ordinary builds never create or read the release identity.
tasks.register<Exec>("signWindowsRelease") {
    dependsOn("assembleRelease")
    val preview = android.signingConfigs.getByName("debug")
    val initialize = providers.gradleProperty("initializeSigning").orNull == "true"
    val rotate = providers.gradleProperty("rotatePreview").orNull == "true"
    val signer = androidComponents.sdkComponents.sdkDirectory.get().asFile
        .resolve("build-tools/${android.buildToolsVersion}/apksigner.bat")
    val script = rootProject.file("tools/Sign-Release.ps1")
    val apk = layout.buildDirectory.file("outputs/apk/release/app-release-unsigned.apk").get().asFile
    val args = mutableListOf("pwsh.exe", "-NoProfile", "-File", script.absolutePath,
        "-Signer", signer.absolutePath, "-Apk", apk.absolutePath, "-Version", android.defaultConfig.versionName!!)
    if (initialize) args += "-Initialize"
    if (rotate) {
        args += listOf("-PreviewStore", preview.storeFile!!.absolutePath, "-PreviewAlias", preview.keyAlias!!)
        environment("YUNO_PREVIEW_PASS", preview.storePassword!!)
    }
    commandLine(args)
}
