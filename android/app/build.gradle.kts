import java.util.Properties

plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "org.mangadownloader.android"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "org.mangadownloader.android"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0-alpha.1"
        ndk.abiFilters += listOf("arm64-v8a", "x86_64")
    }

    buildFeatures.compose = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

val bridgeDir = rootProject.file("bridge")
val goToolsDir = rootProject.layout.buildDirectory.dir("go-tools")
val downloaderAar = layout.buildDirectory.file("go/downloader.aar")
val windows = System.getProperty("os.name").startsWith("Windows")
val executableSuffix = if (windows) ".exe" else ""
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}

val buildGoTools by tasks.registering(Exec::class) {
    workingDir = bridgeDir
    inputs.files(bridgeDir.resolve("go.mod"), bridgeDir.resolve("go.sum"))
    outputs.dir(goToolsDir)
    doFirst { goToolsDir.get().asFile.mkdirs() }
    commandLine(
        "go", "build", "-mod=readonly", "-o", goToolsDir.get().asFile.absolutePath + File.separator,
        "golang.org/x/mobile/cmd/gomobile", "golang.org/x/mobile/cmd/gobind"
    )
}

val bindGoDownloader by tasks.registering(Exec::class) {
    dependsOn(buildGoTools)
    workingDir = bridgeDir
    inputs.files(buildGoTools)
    inputs.files(rootProject.fileTree("..") {
        include("go.mod", "go.sum", "android/bridge/**")
        for (dir in listOf("browser", "core", "downloader", "grabber", "http", "library", "notice", "options", "packer", "pagecheck", "ranges")) {
            include("$dir/**")
        }
        exclude("**/*_test.go", "**/testdata/**")
    })
    outputs.file(downloaderAar)
    doFirst {
        downloaderAar.get().asFile.parentFile.mkdirs()
        val sdk = localProperties.getProperty("sdk.dir")
            ?: System.getenv("ANDROID_HOME")
            ?: System.getenv("ANDROID_SDK_ROOT")
            ?: error("Set sdk.dir in android/local.properties or set ANDROID_HOME.")
        val ndk = File(sdk, "ndk/28.2.13676358")
        check(ndk.isDirectory) { "Install Android NDK 28.2.13676358 in SDK Manager." }
        environment("ANDROID_HOME", sdk)
        environment("ANDROID_NDK_HOME", ndk.absolutePath)
        environment("JAVA_HOME", System.getProperty("java.home"))
        environment("PATH", goToolsDir.get().asFile.absolutePath + File.pathSeparator + System.getenv("PATH"))
    }
    commandLine(
        goToolsDir.get().file("gomobile$executableSuffix").asFile,
        "bind", "-target=android/arm64,android/amd64", "-androidapi=24",
        "-o", downloaderAar.get().asFile, "."
    )
}

dependencies {
    implementation(files(downloaderAar).builtBy(bindGoDownloader))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
}
