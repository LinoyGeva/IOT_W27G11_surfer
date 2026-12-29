import java.util.Properties
import java.util.UUID
import java.util.Base64
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.security.interfaces.ECPublicKey
import groovy.json.JsonSlurper

plugins {
    id("com.android.application") version "9.0.1"
}

val secrets = Properties().apply {
    val source = file("SECRETS.local.properties")
    if (source.isFile) source.inputStream().use { load(it) }
}
repositories {
    google()
    mavenCentral()
    exclusiveContent {
        forRepository {
            maven {
                url = uri("https://maven.pkg.github.com/everysight-maverick/m1-android-maven")
                credentials {
                    username = providers.environmentVariable("GITHUB_ACTOR")
                        .getOrElse(secrets.getProperty("github.user", ""))
                    password = providers.environmentVariable("GITHUB_TOKEN")
                        .getOrElse(secrets.getProperty("github.token", ""))
                }
            }
        }
        filter { includeGroup("com.everysight") }
    }
}

// Public build configuration; see Parameters/README.md.
val simulatorEnabled = providers.gradleProperty("simulatorEnabled").getOrElse("false").also {
    require(it == "true" || it == "false") { "simulatorEnabled must be true or false" }
}
val pairedWifiSetup = providers.gradleProperty("pairedWifiSetup").getOrElse("false").also {
    require(it == "true" || it == "false") { "pairedWifiSetup must be true or false" }
}
val managedWifiSetup = providers.gradleProperty("managedWifiSetup").getOrElse("false").also {
    require(it == "true" || it == "false") { "managedWifiSetup must be true or false" }
    require(it != "true" || pairedWifiSetup == "true") { "managedWifiSetup requires the protected pairedWifiSetup prototype" }
}
val speedUnit = providers.gradleProperty("speedUnit").getOrElse("km/h").also {
    require(it == "km/h" || it == "knots") { "speedUnit must be km/h or knots" }
}
// Temporary local identity until authenticated pairing/sign-in in checkpoint 9D.
val recordingOwnerId = providers.gradleProperty("recordingOwnerId").getOrElse("").also {
    require(it.isEmpty() || runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)) {
        "recordingOwnerId must be a lowercase application surfer UUID"
    }
}
val controllerHost = providers.gradleProperty("controllerHost").getOrElse("").also {
    val address = it.split('.').mapNotNull(String::toIntOrNull)
    require(it.isEmpty() || it == "localhost" || address.size == 4 && address.joinToString(".") == it &&
        address.all { part -> part in 0..255 } && address[0] in 1..223) {
        "controllerHost must be localhost or a canonical unicast IPv4 emulator host, without credentials or a URL path"
    }
}
// Public Firebase client settings only; never a service-account file.
val firebaseConfig = providers.gradleProperty("firebaseConfig").orNull?.let {
    JsonSlurper().parseText(providers.fileContents(layout.projectDirectory.file(it)).asText.get()) as Map<*, *>
}
val controllerProject = firebaseConfig?.get("FIREBASE_PROJECT_ID") as? String ?: ""
val controllerApiKey = firebaseConfig?.get("FIREBASE_API_KEY") as? String ?: ""
val hubSigningPublicKey = firebaseConfig?.get("HUB_SIGNING_PUBLIC_KEY") as? String ?: ""
require(hubSigningPublicKey.isEmpty() || hubSigningPublicKey.matches(Regex("[A-Za-z0-9+/=]+"))) { "HUB_SIGNING_PUBLIC_KEY must be a public SPKI base64 key" }
require(hubSigningPublicKey.isEmpty() || runCatching {
    val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(hubSigningPublicKey)))
    key is ECPublicKey && key.params.curve.field.fieldSize == 256
}.getOrDefault(false)) { "HUB_SIGNING_PUBLIC_KEY must contain only an EC public SPKI key, never private signing material" }
if (firebaseConfig != null) {
    require(firebaseConfig["USE_FIREBASE_EMULATORS"] == false && controllerHost.isEmpty()) {
        "Online Firebase configuration requires USE_FIREBASE_EMULATORS=false and no controllerHost"
    }
    require(controllerProject.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")) && !controllerProject.startsWith("demo-")) {
        "Online Firebase configuration requires a real project ID"
    }
    require(controllerApiKey.matches(Regex("[A-Za-z0-9_-]+")) && controllerApiKey != "demo-key") {
        "Online Firebase configuration requires a public Firebase Web API key"
    }
    require(!firebaseConfig.containsKey("private_key") && !firebaseConfig.containsKey("client_email")) {
        "Service-account credentials must never enter the Android app"
    }
}
val hudColor = providers.gradleProperty("hudColor").getOrElse("#FFBF00").also {
    require(it.matches(Regex("#[0-9a-fA-F]{6}"))) { "hudColor must be #RRGGBB" }
}
val hudBrightness = providers.gradleProperty("hudBrightness").getOrElse("200").toInt().also {
    require(it in 1..255) { "hudBrightness must be between 1 and 255" }
}

// Hardware opt-ins require separately provisioned, per-app GPIO/SMI access.
val physicalButtonEnabled = providers.gradleProperty("physicalButtonEnabled").getOrElse("false").also { require(it in setOf("true", "false")) }
val physicalButtonBcm = providers.gradleProperty("physicalButtonBcm").getOrElse("23").toInt().also { require(it in 0..27) }
val physicalPixelsEnabled = providers.gradleProperty("physicalPixelsEnabled").getOrElse("false").also { require(it in setOf("true", "false")) }
val physicalDebounceMillis = providers.gradleProperty("physicalDebounceMillis").getOrElse("50").toLong().also { require(it in 10..200) }
val physicalPixelsBcm = providers.gradleProperty("physicalPixelsBcm").getOrElse("18").toInt().also { require(it in 0..27 && it != physicalButtonBcm) }
val physicalLongPressMillis = providers.gradleProperty("physicalLongPressMillis").getOrElse("1500").toLong().also { require(it in 500..10000) }
val physicalBlinkMillis = providers.gradleProperty("physicalBlinkMillis").getOrElse("500").toLong().also { require(it in 100..2000) }
val physicalPixelBrightness = providers.gradleProperty("physicalPixelBrightness").getOrElse("32").toInt().also { require(it in 0..255) }
val physicalPixelCycles = providers.gradleProperty("physicalPixelCycles").getOrElse("20").toInt().also { require(it in 8..40) }
val physicalPixelColorOrder = providers.gradleProperty("physicalPixelColorOrder").getOrElse("GRB").also {
    require(it.length == 3 && it.toSet() == setOf('R', 'G', 'B'))
}
val physicalPixelOrder = providers.gradleProperty("physicalPixelOrder").getOrElse("GLASSES,ATLAS,HR,WIFI,SESSION").also {
    require(it.split(',').size == 5 && it.split(',').toSet() == setOf("GLASSES", "ATLAS", "HR", "WIFI", "SESSION"))
}

// Debug-only, read-only native evaluation. This never enables pixel output.
val nativePhysicalProbe = providers.gradleProperty("nativePhysicalProbe").getOrElse("false").also {
    require(it == "true" || it == "false")
}
val physicalProbeOutput = layout.buildDirectory.dir("physicalProbe")
abstract class BuildPhysicalProbe : Exec() {
    @get:OutputDirectory abstract val libraries: DirectoryProperty
}
val buildPhysicalProbe = if (nativePhysicalProbe == "true") tasks.register<BuildPhysicalProbe>("buildPhysicalProbe") {
    libraries.set(physicalProbeOutput.map { it.dir("jniLibs") })
    inputs.dir("main/native")
    inputs.file("tools/build-physical-probe.sh")
    outputs.dir(physicalProbeOutput)
    val sdk = providers.environmentVariable("ANDROID_HOME").getOrElse(rootDir.resolve("../local_data/android-sdk").absolutePath)
    inputs.file("$sdk/ndk/28.2.13676358/source.properties")
    commandLine("sh", rootDir.resolve("tools/build-physical-probe.sh").absolutePath,
        "$sdk/ndk/28.2.13676358", physicalProbeOutput.get().asFile.absolutePath)
} else null

val statusPixelsOutput = layout.buildDirectory.dir("statusPixels")
val buildStatusPixels = if (physicalPixelsEnabled == "true") tasks.register<BuildPhysicalProbe>("buildStatusPixels") {
    libraries.set(statusPixelsOutput.map { it.dir("jniLibs") })
    inputs.file("main/native/status_pixels.cpp")
    inputs.dir("main/native/rpi_ws281x")
    inputs.file("tools/build-status-pixels.sh")
    val sdk = providers.environmentVariable("ANDROID_HOME").getOrElse(rootDir.resolve("../local_data/android-sdk").absolutePath)
    inputs.file("$sdk/ndk/28.2.13676358/source.properties")
    commandLine("sh", rootDir.resolve("tools/build-status-pixels.sh").absolutePath,
        "$sdk/ndk/28.2.13676358", statusPixelsOutput.get().asFile.absolutePath)
} else null

abstract class PrepareSdkKey : DefaultTask() {
    @get:Optional @get:InputFile abstract val key: RegularFileProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @TaskAction fun prepare() {
        val destination = outputDirectory.get().asFile.apply { mkdirs() }.resolve("sdk.key")
        val source = key.orNull?.asFile
        if (source != null) {
            check(source.length() > 0) { "SDK key is empty" }
            source.copyTo(destination, overwrite = true)
        } else {
            destination.delete()
        }
    }
}
val prepareSdkKey = tasks.register<PrepareSdkKey>("prepareSdkKey") {
    val source = rootDir.resolve("../glasses_sdk.key")
    if (source.isFile) key.set(source)
    outputDirectory.set(layout.buildDirectory.dir("generated/sdkAssets"))
}

android {
    namespace = "org.aerovision.hub"
    compileSdk = 36
    defaultConfig {
        applicationId = "org.aerovision.hub"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "NATIVE_PHYSICAL_PROBE", "false")
        buildConfigField("int", "PHYSICAL_BUTTON_BCM", physicalButtonBcm.toString())
        buildConfigField("boolean", "PHYSICAL_BUTTON_ENABLED", physicalButtonEnabled)
        buildConfigField("boolean", "PHYSICAL_PIXELS_ENABLED", physicalPixelsEnabled)
        buildConfigField("long", "PHYSICAL_DEBOUNCE_MILLIS", "${physicalDebounceMillis}L")
        buildConfigField("int", "PHYSICAL_PIXELS_BCM", physicalPixelsBcm.toString())
        buildConfigField("long", "PHYSICAL_LONG_PRESS_MILLIS", "${physicalLongPressMillis}L")
        buildConfigField("long", "PHYSICAL_BLINK_MILLIS", "${physicalBlinkMillis}L")
        buildConfigField("int", "PHYSICAL_PIXEL_BRIGHTNESS", physicalPixelBrightness.toString())
        buildConfigField("int", "PHYSICAL_PIXEL_CYCLES", physicalPixelCycles.toString())
        buildConfigField("String", "PHYSICAL_PIXEL_COLOR_ORDER", "\"$physicalPixelColorOrder\"")
        buildConfigField("String", "PHYSICAL_PIXEL_ORDER", "\"$physicalPixelOrder\"")
        buildConfigField("boolean", "SIMULATOR_ENABLED", simulatorEnabled)
        buildConfigField("boolean", "PAIRED_WIFI_SETUP", "false")
        buildConfigField("boolean", "MANAGED_WIFI_SETUP", "false")
        manifestPlaceholders["managedWifiSetup"] = "false"
        buildConfigField("String", "SPEED_UNIT", "\"$speedUnit\"")
        buildConfigField("String", "RECORDING_OWNER_ID", "\"$recordingOwnerId\"")
        buildConfigField("String", "CONTROLLER_HOST", "\"$controllerHost\"")
        buildConfigField("String", "CONTROLLER_PROJECT_ID", "\"$controllerProject\"")
        buildConfigField("String", "CONTROLLER_API_KEY", "\"$controllerApiKey\"")
        buildConfigField("String", "HUB_SIGNING_PUBLIC_KEY", "\"$hubSigningPublicKey\"")
        buildConfigField("String", "HUD_COLOR", "\"$hudColor\"")
        buildConfigField("int", "HUD_BRIGHTNESS", hudBrightness.toString())
    }
    buildFeatures { buildConfig = true }
    buildTypes.getByName("debug") {
        buildConfigField("boolean", "NATIVE_PHYSICAL_PROBE", nativePhysicalProbe)
        buildConfigField("boolean", "PAIRED_WIFI_SETUP", pairedWifiSetup)
        buildConfigField("boolean", "MANAGED_WIFI_SETUP", managedWifiSetup)
        manifestPlaceholders["managedWifiSetup"] = managedWifiSetup
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        getByName("main") {
            manifest.srcFile("main/AndroidManifest.xml")
            kotlin.directories.apply { clear(); addAll(listOf("main", "maverick", "garmin_hrm", "vakaros_atlas")) }
            res.directories.apply { clear(); add("main/res") }
        }
        getByName("test").kotlin.directories.apply { clear(); addAll(listOf("tests/unit", "../Unit Tests/session_button", "../Unit Tests/leds/hub")) }
        getByName("androidTest").kotlin.directories.apply { clear(); add("tests/android") }
        getByName("debug") {
            manifest.srcFile("tests/appearance/AndroidManifest.xml")
            kotlin.directories.add("tests/appearance")
        }
        getByName("testDebug").kotlin.directories.add("tests/appearance-unit")
    }
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareSdkKey, PrepareSdkKey::outputDirectory)
}
dependencies {
    implementation("androidx.activity:activity:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.9.0")
    implementation("com.everysight:evskit:2.6.2")
    implementation("com.everysight:nativeevskit:2.6.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20220320")
    testImplementation("org.xerial:sqlite-jdbc:3.51.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

if (buildPhysicalProbe != null) {
    androidComponents.onVariants { variant ->
        if (variant.buildType == "debug") variant.sources.jniLibs?.addGeneratedSourceDirectory(buildPhysicalProbe, BuildPhysicalProbe::libraries)
    }
    // Include license and every file-specific copyright notice with the evaluation APK.
    android.sourceSets.getByName("debug").assets.srcDir("main/native/notices")
}
if (buildStatusPixels != null) {
    androidComponents.onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildStatusPixels, BuildPhysicalProbe::libraries)
    }
    android.sourceSets.getByName("main").assets.srcDir("main/native/notices")
}
