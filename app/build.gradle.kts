import com.android.build.api.variant.FilterConfiguration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
    alias(libs.plugins.baselineprofile)
}

// -PperPhoneType: a smaller release APK for each kind of phone (64-bit, 32-bit) instead of one for all.
val perPhoneType = providers.gradleProperty("perPhoneType").isPresent

android {
    namespace = "com.tailrace.app"
    // 37.1 is required by Compose 1.13 / Material 3 1.5; runtime behavior follows targetSdk 36.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.tailrace.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "0.9.6"
        // Runs instrumented tests with HiltTestApplication (see androidTest/HiltTestRunner).
        testInstrumentationRunner = "com.tailrace.app.HiltTestRunner"
    }

    buildTypes {
        debug {
            // Installs next to a release build on the same device.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // libtorrent's native code for phones only (the emulator's x86_64 stays in debug builds).
            if (!perPhoneType) ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            isMinifyEnabled = true
            isShrinkResources = true
            // The same source gives the same APK, whatever commit it was built from.
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    splits {
        abi {
            isEnable = perPhoneType
            reset()
            include("arm64-v8a", "armeabi-v7a")
        }
    }

    packaging {
        // What libraries bring along and nothing in the app reads (their licences are in About).
        resources.excludes += listOf("DebugProbesKt.bin", "META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.version", "kotlin-tooling-metadata.json")
        // libtorrent's library is ~16 MB per ABI: compressed in the APK, the download is about a third.
        jniLibs.useLegacyPackaging = true
    }

    androidResources {
        // The languages the app is translated into (AppLanguage.tags): the system's settings list them
        // too, and texts libraries bring in other languages stay out of the APK.
        generateLocaleConfig = true
        localeFilters += listOf("en", "ar", "de", "es", "fr", "pt-rBR")
    }

    bundle {
        // A bundle would leave out the languages the phone isn't set to, which can be chosen in the app.
        language { enableSplit = false }
    }

    buildFeatures {
        compose = true
        // Settings → About shows the version.
        buildConfig = true
    }

    sourceSets {
        // The HLS test streams are shared: device tests read them as assets, plain JVM tests as resources.
        getByName("test").resources.directories.add("src/androidTest/assets")
        // The exported Room schemas, so a device test can build an old database and migrate it.
        getByName("androidTest").assets.directories.add("schemas")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // OkHttp probes android.util.Log at startup; plain JVM tests get default values instead of a crash log.
        unitTests.isReturnDefaultValues = true
    }
}

baselineProfile {
    // What the app needs to start lies together in the APK (startup-prof.txt says what that is).
    dexLayoutOptimization = true
}

// The builds the baseline profile is recorded with and the benchmarks measure run on an emulator too.
androidComponents {
    // One APK per phone type: each its own version number, as stores want it (the 64-bit one the higher,
    // for phones that take both), and each above any older version's. Android takes the APK for all phones
    // for an older one then: who has one of these goes on with these.
    if (perPhoneType) onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            val rank = listOf("armeabi-v7a", "arm64-v8a").indexOf(abi) + 1
            output.versionCode.set(output.versionCode.map { it * 10 + rank })
        }
    }
    finalizeDsl { android ->
        // Not with an APK per phone type: Android's plugin takes one list of ABIs or the other.
        if (!perPhoneType) android.buildTypes.matching { it.name.startsWith("nonMinified") || it.name.startsWith("benchmark") }.configureEach {
            ndk { abiFilters += "x86_64" }
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

// The Android that Robolectric draws the screens with. It would fetch it by itself on every new
// machine, past Gradle's cache, and Maven Central limits how often one address may download it.
val robolectricAndroid = configurations.create("robolectricAndroid") { isTransitive = false }
val robolectricFiles = tasks.register<Sync>("robolectricFiles") {
    from(robolectricAndroid)
    into(layout.buildDirectory.dir("robolectric"))
}
tasks.withType<Test>().configureEach {
    dependsOn(robolectricFiles)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric").get().asFile.path)
}

dependencies {
    robolectricAndroid(libs.robolectric.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material3.adaptive.layout)
    implementation(libs.compose.material3.adaptive.navigation)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)

    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.okhttp)
    // Installs the baseline profile (src/release/generated/baselineProfiles) so startup and the
    // first scrolls run compiled code.
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.webkit)
    implementation(libs.libtorrent4j)
    // Its native code, built with a thread-safe OpenSSL: the published one crashes (third_party/libtorrent4j).
    listOf("arm64", "arm", "x86_64").forEach {
        implementation(files("../third_party/libtorrent4j/libtorrent4j-android-$it-${libs.versions.libtorrent4j.get()}-threads.jar"))
    }
    baselineProfile(project(":baselineprofile"))

    testImplementation(libs.junit)
    // Another BLAKE3, to check the app's own against.
    testImplementation(libs.bouncycastle.prov)
    // Google's own reckoning with colors, to check ui/theme/Hct.kt against.
    testImplementation(libs.material.components)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    // Screens drawn on the computer, without a phone (ui/screens).
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
}
