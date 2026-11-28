package com.immensly.hook;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowManager;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Replaces the cloned app's `<application>` class. It never touches the original app's
 * own bytecode - it wraps/delegates to it by reflection when one exists - and applies
 * clone-wide behavior (locale/timezone override, dark-mode forcing, screenshot
 * blocking, incognito auto-wipe) purely through public Android APIs.
 *
 * Config comes from `<meta-data>` entries ManifestPatcher injects under `<application>`;
 * see the `META_*` key constants below, which must match ManifestPatcher's constants.
 */
public class HookApplication extends Application {

    private static final String TAG = "ImmenslyHook";

    private static final String META_ORIGINAL_APPLICATION = "immensly.originalApplication";
    private static final String META_LOCALE_TAG = "immensly.localeTag";
    private static final String META_TIMEZONE_ID = "immensly.timeZoneId";
    private static final String META_BLOCK_SCREENSHOTS = "immensly.blockScreenshots";
    private static final String META_FORCE_DARK_MODE = "immensly.forceDarkMode";
    private static final String META_INCOGNITO_WIPE = "immensly.incognitoWipe";
    private static final String META_PROXY_HOST = "immensly.proxyHost";
    private static final String META_PROXY_PORT = "immensly.proxyPort";
    private static final String META_PROXY_TYPE = "immensly.proxyType";
    private static final String META_SPOOF_IDENTIFIERS = "immensly.spoofIdentifiers";
    private static final String META_FAKE_LOCATION = "immensly.fakeLocation";
    private static final String META_FAKE_LATITUDE = "immensly.fakeLatitude";
    private static final String META_FAKE_LONGITUDE = "immensly.fakeLongitude";
    private static final String META_NOTIF_CHANNEL_ISOLATION = "immensly.notifChannelIsolation";

    private Bundle metaData;
    private Application delegate;

    @Override
    protected void attachBaseContext(Context base) {
        metaData = readMetaData(base);

        Context wrapped = base;
        String localeTag = metaData.getString(META_LOCALE_TAG);
        String timeZoneId = metaData.getString(META_TIMEZONE_ID);
        boolean forceDarkMode = metaData.getBoolean(META_FORCE_DARK_MODE, false);
        if (localeTag != null || timeZoneId != null || forceDarkMode) {
            Configuration config = new Configuration(base.getResources().getConfiguration());
            if (localeTag != null) {
                Locale locale = Locale.forLanguageTag(localeTag);
                Locale.setDefault(locale);
                config.setLocale(locale);
            }
            if (forceDarkMode) {
                // Best-effort: only takes effect for apps/resources that branch on
                // uiMode's night-mode bit (e.g. `-night` qualified resources). Apps that
                // hard-code a light theme are unaffected - there is no general way to
                // force a theme Android itself doesn't expose a switch for.
                config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | Configuration.UI_MODE_NIGHT_YES;
            }
            wrapped = base.createConfigurationContext(config);
        }
        if (timeZoneId != null) {
            TimeZone.setDefault(TimeZone.getTimeZone(timeZoneId));
        }

        installProxyIfConfigured();

        if (metaData.getBoolean(META_SPOOF_IDENTIFIERS, false)) {
            IdentitySpoof.init(base);
        }

        if (metaData.getBoolean(META_FAKE_LOCATION, false)) {
            Double lat = metaData.containsKey(META_FAKE_LATITUDE) ? parseDoubleOrNull(metaData.getString(META_FAKE_LATITUDE)) : null;
            Double lon = metaData.containsKey(META_FAKE_LONGITUDE) ? parseDoubleOrNull(metaData.getString(META_FAKE_LONGITUDE)) : null;
            FakeLocation.init(base.getPackageName(), lat, lon);
        }

        if (metaData.getBoolean(META_NOTIF_CHANNEL_ISOLATION, false)) {
            NotificationChannelIsolation.init(readOwnAppLabel(base));
        }

        super.attachBaseContext(wrapped);

        String originalApplicationClass = metaData.getString(META_ORIGINAL_APPLICATION);
        if (originalApplicationClass != null) {
            delegate = instantiateDelegate(originalApplicationClass);
            if (delegate != null) {
                invokeProtected(delegate, "attachBaseContext", Context.class, wrapped);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();

        if (metaData.getBoolean(META_BLOCK_SCREENSHOTS, false)) {
            registerActivityLifecycleCallbacks(new ScreenshotBlocker());
        }
        if (metaData.getBoolean(META_INCOGNITO_WIPE, false)) {
            try {
                startService(new Intent(this, IncognitoWipeService.class));
            } catch (Exception e) {
                Log.w(TAG, "could not start IncognitoWipeService", e);
            }
        }

        if (delegate != null) {
            // delegate's own attachBaseContext already ran from ours above; Application's
            // base field must be set via its own real attach() for onCreate() to have a
            // working getApplicationContext()/getBaseContext() - attachBaseContext(Context)
            // alone (called directly, not through Instrumentation) is sufficient for that,
            // since Application.attach() only forwards to it.
            delegate.onCreate();
        }
    }

    /**
     * Routes this clone's traffic through a user-supplied proxy. This sets the standard
     * JVM proxy system properties (honored by HttpURLConnection and, by default, OkHttp)
     * and installs a process-wide ProxySelector so every URI resolves to it.
     *
     * Scope: covers any code path going through java.net/HttpURLConnection or an
     * OkHttp/Retrofit stack left on its default (system) proxy selection - the vast
     * majority of ordinary app traffic. It does NOT intercept raw sockets, native
     * (NDK) networking, or HTTP clients that explicitly ignore the system proxy
     * (e.g. Cronet/QUIC stacks some apps bundle) - doing that would require a
     * VpnService-level packet capture, which is a materially different and far more
     * invasive feature than everything else this hook does, so it is intentionally
     * not included.
     */
    private void installProxyIfConfigured() {
        String host = metaData.getString(META_PROXY_HOST);
        int port = metaData.getInt(META_PROXY_PORT, -1);
        if (host == null || port <= 0) {
            return;
        }
        String type = metaData.getString(META_PROXY_TYPE, "HTTP");
        final Proxy.Type proxyType = "SOCKS".equals(type) ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
        final SocketAddress address = InetSocketAddress.createUnresolved(host, port);

        if (proxyType == Proxy.Type.HTTP) {
            System.setProperty("http.proxyHost", host);
            System.setProperty("http.proxyPort", String.valueOf(port));
            System.setProperty("https.proxyHost", host);
            System.setProperty("https.proxyPort", String.valueOf(port));
        } else {
            System.setProperty("socksProxyHost", host);
            System.setProperty("socksProxyPort", String.valueOf(port));
        }

        final List<Proxy> proxies = Collections.singletonList(new Proxy(proxyType, address));
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return proxies;
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, java.io.IOException ioe) {
                // Nothing to fail over to - this is the clone's only configured proxy.
            }
        });
    }

    private Bundle readMetaData(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    context.getPackageName(), PackageManager.GET_META_DATA);
            return info.metaData != null ? info.metaData : new Bundle();
        } catch (PackageManager.NameNotFoundException e) {
            return new Bundle();
        }
    }

    /** The clone's own (already-patched) app label, e.g. "Work WhatsApp", for use as a
     *  display-name prefix - never the original, un-cloned app's label. */
    private String readOwnAppLabel(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    context.getPackageName(), PackageManager.GET_META_DATA);
            return context.getPackageManager().getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return context.getPackageName();
        }
    }

    private static Double parseDoubleOrNull(String value) {
        try {
            return value != null ? Double.valueOf(value) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Application instantiateDelegate(String className) {
        try {
            Class<?> clazz = Class.forName(className);
            return (Application) clazz.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            // Never let a delegate construction failure crash the clone - the injected
            // Application still runs fine without it.
            Log.w(TAG, "could not instantiate original Application " + className, t);
            return null;
        }
    }

    private void invokeProtected(Object target, String name, Class<?> paramType, Object arg) {
        try {
            Method m = findMethod(target.getClass(), name, paramType);
            m.setAccessible(true);
            m.invoke(target, arg);
        } catch (Throwable t) {
            Log.w(TAG, "could not invoke " + name + " on delegate Application", t);
        }
    }

    private Method findMethod(Class<?> clazz, String name, Class<?> paramType) throws NoSuchMethodException {
        Class<?> c = clazz;
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, paramType);
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name);
    }

    /** Adds FLAG_SECURE to every Activity window, blocking screenshots and screen recording. */
    private static class ScreenshotBlocker implements ActivityLifecycleCallbacks {
        @Override
        public void onActivityCreated(android.app.Activity activity, Bundle savedInstanceState) {
            activity.getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        }

        @Override public void onActivityStarted(android.app.Activity activity) {}
        @Override public void onActivityResumed(android.app.Activity activity) {}
        @Override public void onActivityPaused(android.app.Activity activity) {}
        @Override public void onActivityStopped(android.app.Activity activity) {}
        @Override public void onActivitySaveInstanceState(android.app.Activity activity, Bundle outState) {}
        @Override public void onActivityDestroyed(android.app.Activity activity) {}
    }
}
