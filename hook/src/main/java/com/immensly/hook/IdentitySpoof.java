package com.immensly.hook;

import android.content.ContentResolver;
import android.content.Context;
import android.net.wifi.WifiInfo;
import android.os.Build;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Drop-in replacements for common device-identifier getters. {@link IdentitySpoofRedirector}
 * (in axml-core, build-time only) rewrites the original app's own call-sites for these exact
 * APIs to invoke the matching static method here instead - same parameter/return shape, so no
 * register layout changes are needed in the patched bytecode.
 *
 * Each clone gets a different, but deterministic (stable across restarts), fake identity
 * derived from its own package name, so re-launching the same clone doesn't look like a new
 * device every time, and distinct clones of the same app look like distinct devices.
 */
public final class IdentitySpoof {

    private static volatile String seed;

    private IdentitySpoof() {}

    static void init(Context context) {
        seed = context.getPackageName();
    }

    public static String getDeviceId(TelephonyManager tm) {
        if (seed == null) {
            try { return tm.getDeviceId(); } catch (SecurityException e) { return null; }
        }
        return fakeImei("deviceId");
    }

    public static String getImei(TelephonyManager tm) {
        if (seed == null) {
            try { return tm.getImei(); } catch (SecurityException e) { return null; }
        }
        return fakeImei("imei");
    }

    public static String getImei(TelephonyManager tm, int slotIndex) {
        if (seed == null) {
            try { return tm.getImei(slotIndex); } catch (SecurityException e) { return null; }
        }
        return fakeImei("imei" + slotIndex);
    }

    public static String getMeid(TelephonyManager tm) {
        if (seed == null) {
            try { return tm.getMeid(); } catch (SecurityException e) { return null; }
        }
        return fakeHex("meid", 14).toUpperCase(java.util.Locale.US);
    }

    public static String getSubscriberId(TelephonyManager tm) {
        if (seed == null) {
            try { return tm.getSubscriberId(); } catch (SecurityException e) { return null; }
        }
        return fakeImei("imsi");
    }

    public static String getSimSerialNumber(TelephonyManager tm) {
        if (seed == null) {
            try { return tm.getSimSerialNumber(); } catch (SecurityException e) { return null; }
        }
        return fakeImei("iccid");
    }

    public static String getLine1Number(TelephonyManager tm) {
        if (seed == null) {
            try { return tm.getLine1Number(); } catch (SecurityException e) { return null; }
        }
        return "";
    }

    public static String getMacAddress(WifiInfo info) {
        if (seed == null) {
            try { return info.getMacAddress(); } catch (SecurityException e) { return null; }
        }
        // Locally-administered bit set (0x02) on the first octet, matching the
        // convention Android itself uses for its own randomized MAC addresses -
        // signals "not a real vendor-assigned address" rather than impersonating one.
        String hex = fakeHex("mac", 10);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            if (i == 0) {
                int firstByte = Integer.parseInt(hex.substring(0, 2), 16) & 0xFC | 0x02;
                sb.append(String.format(java.util.Locale.US, "%02X", firstByte));
            } else {
                sb.append(hex, i, i + 2);
            }
        }
        return sb.toString();
    }

    public static String getSecureString(ContentResolver resolver, String name) {
        if (seed != null && Settings.Secure.ANDROID_ID.equals(name)) {
            return fakeHex("androidId", 16);
        }
        return Settings.Secure.getString(resolver, name);
    }

    public static String getSerial() {
        if (seed == null) {
            try { return Build.getSerial(); } catch (SecurityException e) { return Build.UNKNOWN; }
        }
        return fakeHex("serial", 16).toUpperCase(java.util.Locale.US);
    }

    private static String fakeImei(String purpose) {
        // 15 numeric digits, matching the shape of real IMEI/IMSI/ICCID values apps
        // commonly validate with a simple length/digits-only check.
        StringBuilder digits = new StringBuilder();
        String hex = sha256Hex(seed + ":" + purpose);
        for (int i = 0; i < hex.length() && digits.length() < 15; i++) {
            char c = hex.charAt(i);
            if (Character.isDigit(c)) {
                digits.append(c);
            } else {
                digits.append((Character.digit(c, 16)) % 10);
            }
        }
        while (digits.length() < 15) digits.append('0');
        return digits.toString();
    }

    private static String fakeHex(String purpose, int length) {
        String hex = sha256Hex(seed + ":" + purpose);
        return hex.substring(0, Math.min(length, hex.length()));
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format(java.util.Locale.US, "%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is guaranteed present on every Android runtime; this is unreachable.
            throw new IllegalStateException(e);
        }
    }
}
