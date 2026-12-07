plugins {
    id("com.android.application") version "9.0.1"
}
repositories {
    google()
    mavenCentral()
}
android {
    namespace = "org.aerovision.vakarostest"
    compileSdk = 36
    defaultConfig {
        applicationId = "org.aerovision.vakarostest"
        minSdk = 30
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
}
