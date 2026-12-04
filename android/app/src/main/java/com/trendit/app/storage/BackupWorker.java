package com.trendit.app.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.TimeUnit;

public final class BackupWorker extends Worker {
    private static final String TAG = "TrenditBackupWorker";
    private static final String UNIQUE_PERIODIC = "trendit-automatic-backup";
    private static final String UNIQUE_NOW = "trendit-backup-now";

    public BackupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void scheduleFromPreferences(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences preferences = app.getSharedPreferences(
                BackupEngine.PREFS, Context.MODE_PRIVATE);

        boolean enabled = preferences.getBoolean(BackupEngine.PREF_ENABLED, true);
        int days = preferences.getInt(BackupEngine.PREF_FREQUENCY, 1);

        if (!enabled) {
            WorkManager.getInstance(app).cancelUniqueWork(UNIQUE_PERIODIC);
            return;
        }

        if (days != 1 && days != 7 && days != 30 && days != 90) {
            days = 1;
            preferences.edit().putInt(BackupEngine.PREF_FREQUENCY, days).apply();
        }

        PeriodicWorkRequest request =
                new PeriodicWorkRequest.Builder(BackupWorker.class, days, TimeUnit.DAYS)
                        .addTag(UNIQUE_PERIODIC)
                        .build();

        WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
        );
    }

    public static void enqueueBackupNow(Context context) {
        OneTimeWorkRequest request =
                new OneTimeWorkRequest.Builder(BackupWorker.class)
                        .addTag(UNIQUE_NOW)
                        .build();

        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.REPLACE, request);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            SharedPreferences preferences = getApplicationContext().getSharedPreferences(
                    BackupEngine.PREFS, Context.MODE_PRIVATE);
            if (!preferences.getBoolean(BackupEngine.PREF_ENABLED, true)
                    && !getTags().contains(UNIQUE_NOW)) {
                return Result.success();
            }

            BackupEngine.createAutomaticBackup(getApplicationContext());
            return Result.success();
        } catch (Exception error) {
            Log.e(TAG, "Encrypted automatic backup failed.", error);
            return Result.retry();
        }
    }
}
