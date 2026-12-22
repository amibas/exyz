plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0"
    id("com.google.devtools.ksp") version "2.3.16"
}

val appVersion = providers.gradleProperty("appVersion").orElse("0.1.0")
val appUserAgent = appVersion.map { "Exyz/$it (native Android client)" }
val nativeLibs = layout.buildDirectory.dir("generated/rust")
val targets = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
android {
    namespace = "net.exyz.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "net.exyz.app"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 37
        versionCode = providers.gradleProperty("appVersionCode").orNull?.toInt() ?: 1
        versionName = appVersion.get()
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("main").jniLibs.directories.add(nativeLibs.get().asFile.path)
}

// Drive the NDK compiler directly so a separate cargo-ndk install isn't needed.
val windows = System.getProperty("os.name").startsWith("Windows")
val host = when {
    windows -> "windows-x86_64"
    System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
    else -> "linux-x86_64"
}
val ndkDir = androidComponents.sdkComponents.ndkDirectory
val buildRust = tasks.register("buildRust") {
    inputs.files(rootProject.fileTree("e621-api/src"), rootProject.fileTree("blep-api/src"), rootProject.fileTree("android-bridge/src"))
    inputs.files(listOf("Cargo.toml", "Cargo.lock", "e621-api/Cargo.toml", "blep-api/Cargo.toml", "android-bridge/Cargo.toml").map(rootProject::file))
    inputs.property("userAgent", appUserAgent)
    outputs.dir(nativeLibs)
    doLast {
        val userAgent = appUserAgent.get()
        val bin = ndkDir.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
        val clang = bin.resolve(if (windows) "clang.exe" else "clang").absolutePath
        val ar = bin.resolve(if (windows) "llvm-ar.exe" else "llvm-ar").absolutePath
        for ((abi, triple) in targets) {
            val key = triple.replace('-', '_')
            val target = "--target=${triple}26"
            val process = ProcessBuilder(
                "cargo", "build", "--locked", "--release", "-p", "exyz-bridge", "--target", triple
            )
                .directory(rootDir)
                .redirectErrorStream(true)
                .apply {
                    environment().putAll(mapOf(
                        "CARGO_TARGET_DIR" to rootDir.resolve("target").absolutePath,
                        "EXYZ_ANDROID_USER_AGENT" to userAgent,
                        "CARGO_TARGET_${key.uppercase()}_LINKER" to clang,
                        "CC_$key" to clang,
                        "AR_$key" to ar,
                        "CFLAGS_$key" to target,
                        "RUSTFLAGS" to "-C link-arg=$target -C link-arg=-Wl,-z,max-page-size=16384",
                    ))
                }
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exit = process.waitFor()
            if (exit != 0) {
                throw org.gradle.api.GradleException("cargo build failed for $triple (exit $exit):\n$output")
            }
            val lib = "libexyz_bridge.so"
            rootDir.resolve("target/$triple/release/$lib").copyTo(nativeLibs.get().file("$abi/$lib").asFile, overwrite = true)
        }
    }
}
tasks.named("preBuild").configure { dependsOn(buildRust) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.window:window-core:1.5.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    val media3Version = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui-compose-material3:$media3Version")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.room3:room3-runtime:3.0.3")
    ksp("androidx.room3:room3-compiler:3.0.3")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
