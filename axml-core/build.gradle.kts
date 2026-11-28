plugins {
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    jvmToolchain(11)
}

dependencies {
    // Official AOSP APK signing library (Apache-2.0). Pure Java/Kotlin, no AWT/Swing
    // dependencies, so it runs fine on-device inside an Android process.
    implementation("com.android.tools.build:apksig:8.7.2")

    // Self-signed certificate generation (java.security has no portable X.509 cert
    // builder on Android). Bouncy Castle license (MIT-style), Android-compatible.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    // dexlib2 (Apache-2.0) - the library behind baksmali/smali/apktool for reading,
    // mutating, and writing dex files. Used only for the optional identifier-spoofing
    // feature: redirecting specific call-sites (TelephonyManager/WifiInfo/Settings.Secure/
    // Build getters) to our hook wrapper. Hand-writing a correct dex table
    // sorter/re-indexer would duplicate a lot of well-tested logic for no benefit.
    implementation("com.android.tools.smali:smali-dexlib2:3.0.10")

    testImplementation("org.jetbrains.kotlin:kotlin-test")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
}

tasks.test {
    useJUnitPlatform()
}
