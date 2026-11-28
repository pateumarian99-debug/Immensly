import java.util.Properties

// Plain-JVM module (not an Android library module): its compiled classes are converted
// to a single prebuilt dex (see README for the `d8` command) and injected verbatim into
// cloned APKs as an extra classesN.dex. Written in plain Java - not Kotlin - so the
// injected dex never pulls in kotlin-stdlib classes, keeping it minimal and dependency
// free when dropped into an arbitrary third-party APK.
plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val sdkDir = (localProperties.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME")).orEmpty()
val androidJar = file("$sdkDir/platforms/android-35/android.jar")

dependencies {
    compileOnly(files(androidJar))
}

tasks.named("compileJava") {
    doFirst {
        require(androidJar.exists()) { "android.jar not found at $androidJar - set sdk.dir in local.properties" }
    }
}
