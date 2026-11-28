package com.immensly.hook;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * App-lock PIN gate. Replaces the original app's launcher activity; on a correct PIN it
 * launches the real launcher activity (its class name comes from our own injected
 * `<meta-data>`) and finishes itself. Built entirely from code (no XML layouts/resources,
 * so resources.arsc never needs new entries) and stores only a salted hash of the PIN,
 * never the PIN itself.
 */
public class LockActivity extends Activity {

    private static final String META_ORIGINAL_LAUNCHER = "immensly.originalLauncherActivity";
    private static final String PREFS = "immensly_lock_prefs";
    private static final String KEY_HASH = "pin_hash";
    private static final String KEY_SALT = "pin_salt";

    private SharedPreferences prefs;
    private String originalLauncherActivity;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        originalLauncherActivity = readOriginalLauncherActivity();

        if (prefs.getString(KEY_HASH, null) == null) {
            showPinPrompt("Set a PIN to protect this app", this::setPin);
        } else {
            showPinPrompt("Enter PIN", this::checkPin);
        }
    }

    private void setPin(String pin) {
        if (pin.length() < 4) {
            return;
        }
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String hash = hash(pin, salt);
        prefs.edit()
                .putString(KEY_HASH, hash)
                .putString(KEY_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                .apply();
        launchOriginal();
    }

    private void checkPin(String pin) {
        String storedHash = prefs.getString(KEY_HASH, null);
        String storedSalt = prefs.getString(KEY_SALT, null);
        if (storedHash == null || storedSalt == null) {
            return;
        }
        byte[] salt = Base64.decode(storedSalt, Base64.NO_WRAP);
        if (hash(pin, salt).equals(storedHash)) {
            launchOriginal();
        } else {
            showPinPrompt("Wrong PIN, try again", this::checkPin);
        }
    }

    private void launchOriginal() {
        if (originalLauncherActivity == null) {
            finish();
            return;
        }
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(getPackageName(), originalLauncherActivity));
        startActivity(intent);
        finish();
    }

    private String readOriginalLauncherActivity() {
        try {
            Bundle metaData = getPackageManager().getActivityInfo(
                    getComponentName(), PackageManager.GET_META_DATA).metaData;
            return metaData != null ? metaData.getString(META_ORIGINAL_LAUNCHER) : null;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private static String hash(String pin, byte[] salt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            byte[] result = digest.digest(pin.getBytes("UTF-8"));
            return Base64.encodeToString(result, Base64.NO_WRAP);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private interface PinCallback {
        void onPin(String pin);
    }

    /** Minimal programmatic PIN entry UI: a label, a numeric password field, and a button. */
    private void showPinPrompt(String title, PinCallback callback) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = dp(32);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.WHITE);

        TextView label = new TextView(this);
        label.setText(title);
        label.setTextSize(18);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setGravity(Gravity.CENTER);
        root.addView(label);

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        inputParams.topMargin = dp(16);
        root.addView(input, inputParams);

        Button submit = new Button(this);
        submit.setText("OK");
        submit.setTextColor(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        buttonParams.topMargin = dp(16);
        submit.setOnClickListener((View v) -> callback.onPin(input.getText().toString()));
        root.addView(submit, buttonParams);

        setContentView(root);
    }

    private int dp(int value) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(value * density);
    }
}
