plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.maxos.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "com.maxos.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "0.7.3"
        // -Pabi=arm64-v8a builds a smaller APK for modern phones only.
        buildConfigField("boolean", "DIAG", "false")
        buildConfigField("boolean", "PHONE_CONTROL", "true")
        // Optional pinned Termux APK checksum for the verified installer; empty disables APK installs.
        val termuxHash = providers.gradleProperty("termuxApkSha256").orElse("").get()
        buildConfigField("String", "TERMUX_APK_SHA256", "\"$termuxHash\"")
        ndk { abiFilters += (findProperty("abi") as String?)?.let(::listOf) ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // The key lives outside the repo; scripts/build-release.sh supplies it. Without it, release builds are unsigned.
    val keystore = providers.environmentVariable("MAXOS_KEYSTORE").orNull
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = providers.environmentVariable("MAXOS_KEYSTORE_PASSWORD").get()
                keyAlias = "maxos"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug { buildConfigField("boolean", "DIAG", "true") }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        // Evaluation only. No debug receiver, accessibility service or Power input provider.
        create("restricted") {
            initWith(getByName("release"))
            applicationIdSuffix = ".restricted"
            matchingFallbacks += "release"
            buildConfigField("boolean", "PHONE_CONTROL", "false")
        }
        // The release code with the debug adb hooks, installable next to the real app, to test what R8 did.
        create("staging") {
            initWith(getByName("release"))
            applicationIdSuffix = ".staging"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "DIAG", "true")
        }
    }
    sourceSets.getByName("staging") {
        kotlin.directories += "src/debug/kotlin"
        manifest.srcFile("src/debug/AndroidManifest.xml")
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    // Compressed native libraries keep the sideloaded APK small.
    packaging { jniLibs.useLegacyPackaging = true }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // android.util.Log in plain JVM tests.
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.browser)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.view)
    // Offline wake word. Not on Maven Central: GitHub release v2.0.4, static-link-onnxruntime AAR.
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
}

// Run as plain CLIs: their Gradle plugins lag behind AGP 9's built-in Kotlin.
val ktlint = configurations.create("ktlint")
val detekt = configurations.create("detekt")
dependencies {
    ktlint(libs.ktlint.cli) {
        attributes { attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL)) }
    }
    detekt(libs.detekt.cli)
}
fun ktlintTask(name: String, vararg extra: String) = tasks.register<JavaExec>(name) {
    group = "verification"
    classpath = ktlint
    mainClass = "com.pinterest.ktlint.Main"
    workingDir = rootDir
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    args(*extra, "app/src/**/*.kt")
}
ktlintTask("ktlintCheck")
ktlintTask("ktlintFormat", "-F")
tasks.register<JavaExec>("detekt") {
    group = "verification"
    classpath = detekt
    mainClass = "io.gitlab.arturbosch.detekt.cli.Main"
    workingDir = rootDir
    args("--input", "app/src/main", "--config", "config/detekt.yml", "--build-upon-default-config")
}
