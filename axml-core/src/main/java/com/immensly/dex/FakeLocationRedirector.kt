package com.immensly.dex

/**
 * Redirects the vanilla Android location-acquisition call-sites (`LocationManager`'s
 * `getLastKnownLocation`/`requestLocationUpdates`) in an app's own classes*.dex to the
 * matching static wrapper on the injected `com.immensly.hook.FakeLocation` class, so the
 * app observes a fixed, per-clone fake GPS fix instead of the device's real location.
 *
 * Deliberately does NOT redirect `Location.getLatitude()/getLongitude()` generically:
 * doing so would corrupt every unrelated `Location` object the app ever touches (e.g. one
 * it computed a distance against), not just ones that came from the device's own GPS.
 * Only the acquisition entry points are redirected, so only genuinely-device-sourced fixes
 * are replaced.
 *
 * Known limitation: covers `android.location.LocationManager` only. Apps using Google
 * Play services' `FusedLocationProviderClient` (an async `Task<Location>`-based API) are
 * not covered - redirecting it would need to also intercept Play services' own binder
 * calls, a materially larger scope than a call-site substitution.
 */
object FakeLocationRedirector {

    private const val FAKE_LOCATION_CLASS = "Lcom/immensly/hook/FakeLocation;"

    private val targets = listOf(
        DexCallSiteRedirector.Target(
            "Landroid/location/LocationManager;", "getLastKnownLocation",
            listOf("Ljava/lang/String;"), "Landroid/location/Location;",
            FAKE_LOCATION_CLASS, "getLastKnownLocation", false,
        ),
        DexCallSiteRedirector.Target(
            "Landroid/location/LocationManager;", "requestLocationUpdates",
            listOf("Ljava/lang/String;", "J", "F", "Landroid/location/LocationListener;"), "V",
            FAKE_LOCATION_CLASS, "requestLocationUpdates", false,
        ),
    )

    /** Returns the patched dex bytes, or the original bytes unchanged if nothing matched. */
    fun redirect(dexBytes: ByteArray): ByteArray = DexCallSiteRedirector.redirect(dexBytes, targets)
}
