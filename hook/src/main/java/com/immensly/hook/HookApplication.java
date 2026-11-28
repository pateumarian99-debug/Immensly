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

    private Bundle readMetaData(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    context.getPackageName(), PackageManager.GET_META_DATA);
            return info.metaData != null ? info.metaData : new Bundle();
        } catch (PackageManager.NameNotFoundException e) {
            return new Bundle();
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
