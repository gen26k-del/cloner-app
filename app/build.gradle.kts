import java.io.File
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// v1.0.144: স্থায়ী debug সিগনেচার — CI প্রতিবার নতুন মেশিনে নতুন
// keystore বানিয়ে নিত বলে প্রতিটা বিল্ডের সিগনেচার আলাদা হতো এবং
// আপডেট ইনস্টল হতো না (আনইনস্টল = সব লগইন মোছা)। এখন keystore-এর
// base64 কপি repo-তে (ci/debug.keystore.b64) থাকে; এখানে decode করে
// সেই একই keystore দিয়ে সব বিল্ড সাইন হয় — আপডেট সরাসরি ইনস্টল হবে।
val fixedDebugKeystore: File = rootProject.file("build/fixed-debug.keystore")
run {
    val b64 = rootProject.file("ci/debug.keystore.b64")
    if (b64.exists() && !fixedDebugKeystore.exists()) {
        fixedDebugKeystore.parentFile.mkdirs()
        fixedDebugKeystore.writeBytes(
            Base64.getDecoder().decode(b64.readText().trim())
        )
    }
}

// v1.0.148: আসল লোগো হুবহু — v1.0.146/147-এ লোগোটা vector-এ নতুন করে
// আঁকা হয়েছিল; adaptive icon-এর crop/zoom-এ মাপ মিলছিল না বলে মালিক
// বাতিল করেছেন। এখন আসল xxxhdpi PNG-টার base64 কপি repo-তে
// (ci/logo-xxxhdpi.b64) থাকে; এখানে decode করে generated res dir-এ
// drawable-nodpi/ic_launcher_orig.png হিসেবে বসানো হয়, আর
// mipmap-anydpi-v26-এর ic_launcher সেই bitmap-কেই point করে — ফলে
// launcher হুবহু আসল ছবিটাই দেখায়, নতুন করে আঁকা কিছু না।
val logoResDir: File = layout.buildDirectory.dir("generated/logoRes").get().asFile
run {
    val b64 = rootProject.file("ci/logo-xxxhdpi.b64")
    val out = File(logoResDir, "drawable-nodpi/ic_launcher_orig.png")
    if (b64.exists() && !out.exists()) {
        out.parentFile.mkdirs()
        out.writeBytes(Base64.getDecoder().decode(b64.readText().trim()))
    }
}

android {
    namespace = "com.example.cloner"
    compileSdk = 35

    sourceSets {
        getByName("main") {
            res.srcDir(logoResDir)
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = fixedDebugKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    defaultConfig {
        applicationId = "com.example.cloner"
        minSdk = 26
        // BlackBox ফর্ক ইচ্ছা করে targetSdk 28 রাখে — নতুন Android-এর
        // আচরণ পরিবর্তনে hook ভাঙা এড়াতে। ব্যক্তিগত ব্যবহারে ঠিক আছে।
        targetSdk = 28
        versionCode = 181
        versionName = "1.0.196"
    }

    // Lab edition (2026-12-12, rifa approved): separate test app that
    // installs BESIDE the real CloneMe (own package/UID/data), so the
    // microG experiment can never touch his working Facebook clone.
    flavorDimensions += "edition"
    productFlavors {
        create("standard") {
            dimension = "edition"
            manifestPlaceholders["appLabel"] = "CloneMe"
        }
        create("lab") {
            dimension = "edition"
            applicationIdSuffix = ".lab"
            versionNameSuffix = "-lab"
            manifestPlaceholders["appLabel"] = "CloneMe Lab"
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")

    // BlackBox ভার্চুয়াল ইঞ্জিন
    implementation(project(":blackbox:Bcore"))
}

// Lab CI: the workflow uploads app/build/outputs/apk/debug/app-debug.apk
// and the GitHub integration cannot edit workflow files, so copy the
// lab APK to that path after the lab build.
tasks.configureEach {
    if (name == "assembleLabDebug") doLast {
        val src = layout.buildDirectory
            .file("outputs/apk/lab/debug/app-lab-debug.apk").get().asFile
        val dstDir = layout.buildDirectory
            .dir("outputs/apk/debug").get().asFile
        if (src.exists()) {
            dstDir.mkdirs()
            src.copyTo(File(dstDir, "app-debug.apk"), overwrite = true)
        }
    }
}
