plugins {
    id("com.android.application") version "8.9.2"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}

val nativeLibs = layout.buildDirectory.dir("generated/rust")
val targets = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
android {
    namespace = "net.exyz.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "net.exyz.app"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("appVersionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("appVersion").getOrElse("0.1.0")
        ndk { abiFilters += targets.keys }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("main").jniLibs.srcDir(nativeLibs)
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
    inputs.files(rootProject.fileTree("e621-api/src"), rootProject.fileTree("android-bridge/src"))
    inputs.files(listOf("Cargo.toml", "Cargo.lock", "e621-api/Cargo.toml", "android-bridge/Cargo.toml").map(rootProject::file))
    outputs.dir(nativeLibs)
    doLast {
        val bin = ndkDir.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
        val clang = bin.resolve(if (windows) "clang.exe" else "clang").absolutePath
        val ar = bin.resolve(if (windows) "llvm-ar.exe" else "llvm-ar").absolutePath
        for ((abi, triple) in targets) {
            val key = triple.replace('-', '_')
            val target = "--target=${triple}26"
            project.exec {
                workingDir(rootDir)
                environment("CARGO_TARGET_DIR", rootDir.resolve("target"))
                environment("CARGO_TARGET_${key.uppercase()}_LINKER", clang)
                environment("CC_$key", clang)
                environment("AR_$key", ar)
                environment("CFLAGS_$key", target)
                environment("RUSTFLAGS", "-C link-arg=$target -C link-arg=-Wl,-z,max-page-size=16384")
                commandLine("cargo", "build", "--locked", "--release", "-p", "exyz-bridge", "--target", triple)
            }
            val lib = "libexyz_bridge.so"
            rootDir.resolve("target/$triple/release/$lib").copyTo(nativeLibs.get().file("$abi/$lib").asFile, overwrite = true)
        }
    }
}
tasks.named("preBuild").configure { dependsOn(buildRust) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
}
