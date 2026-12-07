package com.trendit.app;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;
import com.trendit.app.storage.TrenditStoragePlugin;
import com.trendit.app.storage.BackupEngine;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(NativePushPlugin.class);
        registerPlugin(TrenditStoragePlugin.class);
        super.onCreate(savedInstanceState);
        // Create the social notification channel before FCM displays background pushes.
        com.trendit.app.push.TrenditNotification.ensureChannel(getApplicationContext());
        try {
            BackupEngine.initialize(getApplicationContext());
            BackupEngine.scheduleFromPreferences(getApplicationContext());
        } catch (Exception error) {
            android.util.Log.e("TrenditStorage", "Encrypted storage initialisation failed.", error);
        }
    }
}
