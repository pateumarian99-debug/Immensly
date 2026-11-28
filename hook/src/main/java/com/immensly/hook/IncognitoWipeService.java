package com.immensly.hook;

import android.app.ActivityManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/**
 * Started once from {@link HookApplication#onCreate()}. When the user swipes the clone
 * away from Recents, {@link #onTaskRemoved} fires and wipes the clone's own data via the
 * public {@link ActivityManager#clearApplicationUserData()} API (available since API 19)
 * - a legitimate, documented way for an app to clear its own storage, not a hack.
 */
public class IncognitoWipeService extends Service {

    private static final String TAG = "ImmenslyHook";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am != null) {
            boolean cleared = am.clearApplicationUserData();
            Log.i(TAG, "incognito wipe on task removal: cleared=" + cleared);
        }
        stopSelf();
    }
}
