plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// La versione è quella di Cargo.toml, come su Windows.
val argosVersion = Regex("""(?m)^version = "(\d+)\.(\d+)\.(\d+)""")
    .find(rootDir.resolve("../Cargo.toml").readText())!!.groupValues.drop(1)
val nativeLibs = layout.buildDirectory.dir("native")

android {
    namespace = "argos"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.rrimoe.argos"
        minSdk = 26
        targetSdk = 35
        versionName = argosVersion.joinToString(".")
        versionCode = argosVersion.fold(0) { code, n -> code * 1000 + n.toInt() }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    buildFeatures { buildConfig = true }
    sourceSets["main"].jniLibs.srcDir(nativeLibs)
    val keystore = System.getenv("ARGOS_KEYSTORE")
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("ARGOS_KEYSTORE_PASSWORD")
            keyAlias = "argos"
            keyPassword = System.getenv("ARGOS_KEYSTORE_PASSWORD")
        }
    }
    // Si prova la stessa app che si pubblica.
    testBuildType = "release"
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

// Le regole in Rust, compilate per i processori dei telefoni.
val cargoNdk = tasks.register<Exec>("cargoNdk") {
    workingDir = rootDir.resolve("..")
    commandLine(
        "cargo", "ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64", "-P", "26",
        "-o", nativeLibs.get().asFile.path, "build", "--release", "--locked", "-p", "argos-android",
    )
}
tasks.named("preBuild") { dependsOn(cargoNdk) }

dependencies {
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.core:core:1.16.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
