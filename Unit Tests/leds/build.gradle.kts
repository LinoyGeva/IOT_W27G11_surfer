plugins { id("com.android.application") version "9.0.1" }
repositories { google(); mavenCentral() }
val sharedSources = layout.buildDirectory.dir("sharedPixelSources")
val prepareSharedPixels = tasks.register<Sync>("prepareSharedPixels") {
    from(rootDir.resolve("../../raspberry_pi_hub/main")) { include("NativeStatusPixels.kt", "SmiWaveform.kt") }
    into(sharedSources)
}
android {
    namespace = "org.aerovision.ledtest"
    compileSdk = 36
    defaultConfig { applicationId = "org.aerovision.ledtest"; minSdk = 30; targetSdk = 36 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    sourceSets.getByName("main").kotlin.directories.add(sharedSources.get().asFile.absolutePath)
}
tasks.named("preBuild").configure { dependsOn(prepareSharedPixels) }
dependencies { testImplementation("junit:junit:4.13.2") }

abstract class BuildTestNative : Exec() {
    @get:OutputDirectory abstract val libraries: DirectoryProperty
}
val nativeOutput = layout.buildDirectory.dir("statusPixels")
val buildTestNative = tasks.register<BuildTestNative>("buildTestNative") {
    libraries.set(nativeOutput.map { it.dir("jniLibs") })
    inputs.file("tools/build-native.sh")
    inputs.file(rootDir.resolve("../../raspberry_pi_hub/tools/build-status-pixels.sh"))
    inputs.file(rootDir.resolve("../../raspberry_pi_hub/main/native/status_pixels.cpp"))
    inputs.dir(rootDir.resolve("../../raspberry_pi_hub/main/native/rpi_ws281x"))
    outputs.dir(nativeOutput)
    val sdk = providers.environmentVariable("ANDROID_HOME").getOrElse(rootDir.resolve("../../local_data/android-sdk").absolutePath)
    commandLine("sh", rootDir.resolve("tools/build-native.sh").absolutePath,
        "$sdk/ndk/28.2.13676358", nativeOutput.get().asFile.absolutePath)
}
androidComponents.onVariants { variant -> variant.sources.jniLibs?.addGeneratedSourceDirectory(buildTestNative, BuildTestNative::libraries) }
android.sourceSets.getByName("main").assets.srcDir("../../raspberry_pi_hub/main/native/notices")
