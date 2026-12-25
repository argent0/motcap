import java.util.Properties

import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// MediaPipe pose models: downloaded once into <repo>/models (git-ignored), packed as assets.
val poseModelDir = rootProject.layout.projectDirectory.dir("models/mediapipe")
val poseModels = mapOf(
    "pose_landmarker_heavy.task" to
        "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_heavy/float16/latest/pose_landmarker_heavy.task",
    "pose_landmarker_full.task" to
        "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task",
)
val downloadPoseModels by tasks.registering {
    description = "Download the MediaPipe pose models into models/mediapipe"
    outputs.dir(poseModelDir)
    doLast {
        for ((name, url) in poseModels) {
            val f = poseModelDir.file(name).asFile
            if (f.exists() && f.length() > 0) continue
            f.parentFile.mkdirs()
            val tmp = File(f.parentFile, "$name.part")
            URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(tmp.renameTo(f)) { "could not move $tmp to $f" }
            logger.lifecycle("downloaded $name (${f.length() / 1_000_000} MB)")
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadPoseModels) }

// The user build must not reach the network: no INTERNET permission in its merged manifests.
val checkUserBuildOffline by tasks.registering {
    description = "Fail if a user-flavor merged manifest has the INTERNET permission"
    dependsOn("processUserDebugManifest", "processUserReleaseManifest")
    val dir = layout.buildDirectory.dir("intermediates/merged_manifests")
    doLast {
        val manifests = dir.get().asFile.walkTopDown()
            .filter { it.name == "AndroidManifest.xml" && it.path.contains("user", ignoreCase = true) }.toList()
        check(manifests.isNotEmpty()) { "no user-flavor merged manifest under ${dir.get()}" }
        for (m in manifests) check("android.permission.INTERNET\"" !in m.readText()) { "$m has the INTERNET permission" }
        logger.lifecycle("user build offline: ${manifests.size} merged manifests, no INTERNET")
    }
}
tasks.matching { it.name == "check" }.configureEach { dependsOn(checkUserBuildOffline) }

android {
    namespace = "com.motcap"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.motcap"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    // Release signing: the key and its passwords live outside the repo, in the properties file
    // (storeFile, storePassword, keyAlias, keyPassword) named by motcap.signing, set in
    // ~/.gradle/gradle.properties or with -Pmotcap.signing=<path>; else
    // ~/.android/motcap-release.properties. Without one, release APKs come out unsigned.
    val signingProps = (findProperty("motcap.signing") as String?)?.let(::file)
        ?: File(System.getProperty("user.home"), ".android/motcap-release.properties")
    val releaseSigning = if (signingProps.isFile) {
        val p = Properties().apply { signingProps.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    } else null

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = releaseSigning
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
        buildConfig = true
    }
    androidResources {
        // MediaPipe memory-maps the model, which needs it stored uncompressed.
        noCompress += "task"
    }
    sourceSets["main"].assets.srcDir(poseModelDir)

    // Two builds from one codebase (PLAN.md, "Builds: user and developer"). Flavor code lives in
    // src/dev and src/user (and src/testDev, src/testUser); their manifests merge over main.
    flavorDimensions += "build"
    productFlavors {
        // Mine: the user build plus Send, the receiver and its pairing, New exercise and recipe
        // sync. INTERNET, cleartext HTTP to the receiver only. Since 2026-12-25 its id is
        // com.motcap.test: the app under the old id was signed with another computer's debug key.
        create("dev") {
            dimension = "build"
            isDefault = true
            applicationIdSuffix = ".test"
        }
        // Release: works on the phone alone. No upload code, no INTERNET permission. Its own id
        // (provisional) so it can sit beside the developer build.
        create("user") {
            dimension = "build"
            applicationIdSuffix = ".user"
        }
    }
}

dependencies {
    implementation(project(":analysis"))

    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // Burning the skeleton into shared videos.
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("com.google.mediapipe:tasks-vision:1.4.0")

    testImplementation("junit:junit:4.13.2")
}
