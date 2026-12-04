package com.trendit.app.storage;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public class BackupWorker extends Worker {
    public BackupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            if (!BackupEngine.preferences(getApplicationContext()).getBoolean(BackupEngine.KEY_ENABLED, true)) {
                return Result.success();
            }
            BackupEngine.createBackup(getApplicationContext());
            return Result.success();
        } catch (Exception error) {
            android.util.Log.e("TrenditBackup", "Encrypted backup failed; WorkManager will retry.", error);
            return Result.retry();
        }
    }
}
