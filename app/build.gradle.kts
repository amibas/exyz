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
val supportedAbis = targets.keys.joinToString(",")
val rustAbis = providers.gradleProperty("rustAbis").orElse(supportedAbis).get()
val requestedAbis = rustAbis.split(',').map(String::trim)
val uniqueAbis = requestedAbis.toSet()
if (requestedAbis.isEmpty() || uniqueAbis.size != requestedAbis.size || !targets.keys.containsAll(uniqueAbis)) {
    throw GradleException("Invalid -PrustAbis='$rustAbis'. Use a unique comma-separated subset of $supportedAbis.")
}
val selectedTargets = targets.filterKeys { it in uniqueAbis }
val splitApks = providers.gradleProperty("splitApks").orNull.toBoolean()
if (splitApks && selectedTargets.size != targets.size) {
    throw GradleException("-PsplitApks=true requires both Rust targets. Use -PrustAbis=$supportedAbis.")
}

val rustProfile = providers.gradleProperty("rustProfile").orElse("release").get()
if (rustProfile != "debug" && rustProfile != "release") {
    throw GradleException("Invalid -PrustProfile='$rustProfile'. Use debug or release.")
}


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
        if (!splitApks) {
            ndk {
                if ("arm64-v8a" in selectedTargets) abiFilters += "arm64-v8a"
                if ("x86_64" in selectedTargets) abiFilters += "x86_64"
            }
        }
    }

    if (splitApks) {
        // The universal output also includes native libraries from dependencies.
        packaging.jniLibs.excludes += setOf("lib/armeabi-v7a/**", "lib/x86/**")
        splits.abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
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
    inputs.files(rootProject.file("Cargo.toml"), rootProject.file("Cargo.lock"))
    for (crate in listOf("apis/e621-api", "apis/blep-api", "apis/floofgens-api", "android-bridge")) {
        inputs.files(rootProject.fileTree("$crate/src"), rootProject.file("$crate/Cargo.toml"))
    }
    inputs.property("userAgent", appUserAgent)
    inputs.property("rustAbis", selectedTargets.keys.toList())
    inputs.property("rustProfile", rustProfile)
    // Own the entire generated JNI directory so changes can remove obsolete ABI outputs.
    outputs.dir(nativeLibs)
    doLast {
        val userAgent = appUserAgent.get()
        val bin = ndkDir.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
        val clang = bin.resolve(if (windows) "clang.exe" else "clang").absolutePath
        val ar = bin.resolve(if (windows) "llvm-ar.exe" else "llvm-ar").absolutePath
        for (triple in selectedTargets.values) {
            val key = triple.replace('-', '_')
            val target = "--target=${triple}26"
            val command = mutableListOf("cargo", "build", "--locked", "-p", "exyz-bridge", "--target", triple)
            if (rustProfile == "release") command.add("--release")
            val process = ProcessBuilder(command)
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
                throw GradleException("cargo build failed for $triple (exit $exit):\n$output")
            }
        }

        val generatedLibs = nativeLibs.get()
        for (abi in targets.keys - selectedTargets.keys) {
            val staleAbi = generatedLibs.dir(abi).asFile
            if (!staleAbi.deleteRecursively()) {
                throw GradleException("Could not remove stale Rust libraries from $staleAbi")
            }
        }
        val lib = "libexyz_bridge.so"
        for ((abi, triple) in selectedTargets) {
            rootDir.resolve("target/$triple/$rustProfile/$lib")
                .copyTo(generatedLibs.file("$abi/$lib").asFile, overwrite = true)
        }
    }
}
tasks.named("preBuild").configure { dependsOn(buildRust) }

if (selectedTargets.size != targets.size || rustProfile != "release") {
    val appPath = project.path
    val error = "Release tasks require -PrustAbis=$supportedAbis and -PrustProfile=release. " +
        "Remove the local Rust overrides or use those values."
    gradle.projectsEvaluated {
        val allTasks = mutableListOf<Task>()
        gradle.rootProject.allprojects.forEach { currentProject ->
            allTasks.addAll(currentProject.tasks.withType(Task::class.java).toList())
        }
        fun taskNameMatches(candidate: String, selector: String): Boolean {
            if (candidate.startsWith(selector)) return true
            var previous = -1
            for (char in selector) {
                val index = candidate.indexOf(char, previous + 1)
                if (index < 0 || (previous >= 0 && index != previous + 1 && !candidate[index].isUpperCase())) {
                    return false
                }
                previous = index
            }
            return previous >= 0
        }

        val requestedRelease = gradle.startParameter.taskNames.any { request ->
            val separator = request.lastIndexOf(':')
            val requestedProject = if (separator >= 0) {
                request.substring(0, separator).ifEmpty { ":" }.let { path -> if (path.startsWith(":")) path else ":$path" }
            } else {
                null
            }
            val requestedName = request.substring(separator + 1)
            val aggregateReleaseTasks = setOf("assemble", "build", "bundle", "check", "test", "connectedCheck", "install")
            allTasks.any { candidate ->
                (requestedProject == null || candidate.project.path == requestedProject) &&
                    taskNameMatches(candidate.name, requestedName) &&
                    candidate.project.path == appPath &&
                    (candidate.name.contains("Release") || candidate.name in aggregateReleaseTasks)
            }
        }
        if (requestedRelease) throw GradleException(error)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.window:window-core:1.5.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-navigation3:2.11.1")
    val nav3Version = "1.2.2"
    implementation("androidx.navigation3:navigation3-runtime:$nav3Version")
    implementation("androidx.navigation3:navigation3-ui:$nav3Version")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    val media3Version = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui-compose-material3:$media3Version")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("androidx.room3:room3-runtime:3.0.3")
    ksp("androidx.room3:room3-compiler:3.0.3")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.json:json:20261213")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
