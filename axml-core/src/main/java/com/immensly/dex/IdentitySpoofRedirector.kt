package com.immensly.dex

/**
 * Redirects well-known device-identifier getter call-sites (TelephonyManager, WifiInfo,
 * Settings.Secure, Build) in an app's own classes*.dex to the matching static wrapper on
 * the injected `com.immensly.hook.IdentitySpoof` class, so they return a per-clone fake
 * value instead of the device's real identity. See [DexCallSiteRedirector] for the engine.
 */
object IdentitySpoofRedirector {

    private const val SPOOF_CLASS = "Lcom/immensly/hook/IdentitySpoof;"

    private val targets = listOf(
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getDeviceId", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getDeviceId", false),
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getImei", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getImei", false),
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getImei", listOf("I"), "Ljava/lang/String;", SPOOF_CLASS, "getImei", false),
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getMeid", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getMeid", false),
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getSubscriberId", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getSubscriberId", false),
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getSimSerialNumber", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getSimSerialNumber", false),
        DexCallSiteRedirector.Target("Landroid/telephony/TelephonyManager;", "getLine1Number", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getLine1Number", false),
        DexCallSiteRedirector.Target("Landroid/net/wifi/WifiInfo;", "getMacAddress", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getMacAddress", false),
        DexCallSiteRedirector.Target(
            "Landroid/provider/Settings\$Secure;", "getString",
            listOf("Landroid/content/ContentResolver;", "Ljava/lang/String;"), "Ljava/lang/String;",
            SPOOF_CLASS, "getSecureString", true,
        ),
        DexCallSiteRedirector.Target("Landroid/os/Build;", "getSerial", emptyList(), "Ljava/lang/String;", SPOOF_CLASS, "getSerial", true),
    )

    /** Returns the patched dex bytes, or the original bytes unchanged if nothing matched. */
    fun redirect(dexBytes: ByteArray): ByteArray = DexCallSiteRedirector.redirect(dexBytes, targets)
}
