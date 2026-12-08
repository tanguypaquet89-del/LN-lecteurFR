plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.secrets)
}

android {
    namespace = "com.nahrahviing.lecteurnovel"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.nahrahviing.lecteurnovel"
        minSdk = 24
        targetSdk = 35
        versionCode = 10
        versionName = "1.4.0-beta05"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Serialization, Network, Parser & Image Loading
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.compose)
    implementation(libs.jsoup)

    
    // Hilt & WorkManager
    implementation(libs.dagger.hilt.android)
    ksp(libs.dagger.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    // Google Drive Sync
    implementation(libs.google.play.services.auth)
    implementation(libs.google.api.client.android) {
        exclude(group = "org.apache.httpcomponents")
        exclude(module = "guava-jdk5")
    }
    implementation(libs.google.api.services.drive) {
        exclude(group = "org.apache.httpcomponents")
        exclude(module = "guava-jdk5")
    }

    // On-device llama.cpp GGUF runtime (arm64-v8a) & ONNX Runtime (LaBSE / E5 quality scoring)
    implementation(libs.llama.android)
    implementation(libs.onnxruntime.android)

    // Unit Testing
    testImplementation(libs.junit)
}


secrets {
    propertiesFileName = ".env"
    defaultPropertiesFileName = ".env.example"
}

val copyDebugApkToRoot by tasks.registering {
    val sourceApk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk")
    val apksDir = rootProject.layout.projectDirectory.dir("apks")
    val targetApk = apksDir.file("LN-lecteurFR-debug.apk")
    val legacyRootApk = rootProject.layout.projectDirectory.file("apk a jour.apk")
    val artifactDebugApk = rootProject.layout.projectDirectory.file(
        ".aistudio/artifacts/brain/4fe09f19-3949-493b-ab84-556845f43995/LN-lecteurFR-debug.apk"
    )
    inputs.file(sourceApk)
    outputs.file(targetApk)
    outputs.file(artifactDebugApk)
    outputs.upToDateWhen { false }
    mustRunAfter("packageDebug")
    doLast {
        val src = sourceApk.get().asFile
        require(src.exists() && src.length() > 0L) { "Missing built APK at ${src.absolutePath}" }
        val dst = targetApk.asFile
        dst.parentFile?.mkdirs()
        src.copyTo(dst, overwrite = true)
        check(dst.exists() && dst.length() == src.length()) { "Failed to copy APK to ${dst.absolutePath}" }
        legacyRootApk.asFile.takeIf { it.exists() }?.delete()

        val artDir = artifactDebugApk.asFile.parentFile
        if (artDir != null && (artDir.exists() || artDir.mkdirs())) {
            src.copyTo(artifactDebugApk.asFile, overwrite = true)
        }
    }
}

val copyReleaseApkToArtifacts by tasks.registering {
    val releaseDir = layout.buildDirectory.dir("outputs/apk/release")
    val apksDir = rootProject.layout.projectDirectory.dir("apks")
    val targetReleaseApk = apksDir.file("LN-lecteurFR-release.apk")
    val artifactReleaseApk = rootProject.layout.projectDirectory.file(
        ".aistudio/artifacts/brain/4fe09f19-3949-493b-ab84-556845f43995/LN-lecteurFR-release.apk"
    )
    inputs.dir(releaseDir)
    outputs.file(targetReleaseApk)
    outputs.file(artifactReleaseApk)
    outputs.upToDateWhen { false }
    mustRunAfter("packageRelease")
    doLast {
        val src = releaseDir.get().asFile.listFiles()?.firstOrNull { it.extension == "apk" }
        require(src != null && src.exists() && src.length() > 0L) {
            "Missing built release APK in ${releaseDir.get().asFile.absolutePath}"
        }
        val dst = targetReleaseApk.asFile
        dst.parentFile?.mkdirs()
        src.copyTo(dst, overwrite = true)
        check(dst.exists() && dst.length() == src.length()) { "Failed to copy release APK to ${dst.absolutePath}" }

        val artDst = artifactReleaseApk.asFile
        artDst.parentFile?.mkdirs()
        src.copyTo(artDst, overwrite = true)
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    finalizedBy(copyDebugApkToRoot)
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy(copyReleaseApkToArtifacts)
}
