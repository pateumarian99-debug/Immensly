package com.immensly.hook;

import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Drop-in replacements for {@link LocationManager}'s location-acquisition methods.
 * {@link com.immensly.dex.FakeLocationRedirector} (in axml-core, build-time only) rewrites
 * the original app's own call-sites for these exact APIs to invoke the matching static
 * method here instead - same parameter/return shape, so no register layout changes are
 * needed in the patched bytecode.
 *
 * Each clone gets a fixed fake fix: either an explicit lat/lng chosen in the Immensly UI,
 * or (if none was chosen) one deterministically derived from the clone's own package name,
 * so re-launching the same clone always reports the same spot.
 */
public final class FakeLocation {

    private static volatile Location fake;

    private FakeLocation() {}

    static void init(String seed, Double latitude, Double longitude) {
        Location location = new Location("gps");
        if (latitude != null && longitude != null) {
            location.setLatitude(latitude);
            location.setLongitude(longitude);
        } else {
            double[] derived = derive(seed);
            location.setLatitude(derived[0]);
            location.setLongitude(derived[1]);
        }
        location.setAccuracy(5f);
        location.setAltitude(0);
        location.setTime(System.currentTimeMillis());
        location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        fake = location;
    }

    public static Location getLastKnownLocation(LocationManager lm, String provider) {
        if (fake == null) {
            try { return lm.getLastKnownLocation(provider); } catch (SecurityException e) { return null; }
        }
        return fake;
    }

    public static void requestLocationUpdates(LocationManager lm, String provider, long minTimeMs, float minDistanceM, LocationListener listener) {
        if (fake == null) {
            try { lm.requestLocationUpdates(provider, minTimeMs, minDistanceM, listener); } catch (SecurityException ignored) { }
            return;
        }
        // No real periodic updates to subscribe to - the fake fix never moves, so a
        // single immediate callback is the whole contract apps actually rely on.
        listener.onLocationChanged(fake);
    }

    /** Deterministic, but not meaningfully "random": a stable latitude/longitude pair derived from [seed]. */
    private static double[] derive(String seed) {
        String hex = sha256Hex(seed + ":location");
        long latBits = Long.parseLong(hex.substring(0, 8), 16);
        long lonBits = Long.parseLong(hex.substring(8, 16), 16);
        double lat = ((latBits % 18000) / 100.0) - 90.0;
        double lon = ((lonBits % 36000) / 100.0) - 180.0;
        return new double[]{lat, lon};
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
