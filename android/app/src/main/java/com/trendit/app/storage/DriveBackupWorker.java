package com.trendit.app.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class DriveBackupWorker extends Worker {
    private static final String TAG = "TrenditDriveAutoBackup";
    private static final String PREFS = "trendit_drive_auto_backup";
    private static final String PREF_ENABLED = "automatic_enabled";
    private static final String PREF_FREQUENCY = "frequency_days";
    private static final String PREF_LAST_SUCCESS = "last_success_time";
    private static final String PREF_LAST_FILE = "last_backup_file";
    private static final String PREF_LAST_ERROR = "last_error";
    private static final String PREF_REAUTH = "requires_authorization";
    private static final String PREF_PASSWORD = "encrypted_password";
    private static final String KEY_ALIAS = "trendit_drive_backup_password_v1";
    private static final String DRIVE_PREFS = "trendit_drive_account";
    private static final String UNIQUE_PERIODIC = "trendit-drive-automatic-backup";
    private static final String UNIQUE_NOW = "trendit-drive-backup-now";
    private static final String DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.appdata";

    public DriveBackupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void scheduleFromPreferences(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(PREF_ENABLED, false);
        boolean linked = app.getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean("drive_linked", false);

        if (!enabled || !linked) {
            WorkManager.getInstance(app).cancelUniqueWork(UNIQUE_PERIODIC);
            return;
        }

        int days = prefs.getInt(PREF_FREQUENCY, 1);
        if (days != 1 && days != 7 && days != 30 && days != 90) days = 1;

        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                DriveBackupWorker.class, days, TimeUnit.DAYS
        ).addTag(UNIQUE_PERIODIC).build();

        WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request
        );
    }

    public static void enqueueBackupNow(Context context) {
        Context app = context.getApplicationContext();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(DriveBackupWorker.class)
                .addTag(UNIQUE_NOW).build();
        WorkManager.getInstance(app).enqueueUniqueWork(
                UNIQUE_NOW, ExistingWorkPolicy.REPLACE, request
        );
    }

    public static void savePassword(Context context, String password) throws Exception {
        if (password == null || password.length() < 10) {
            throw new Exception("Drive backup password must contain at least 10 characters.");
        }
        byte[] plain = password.getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(plain);
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(PREF_PASSWORD, Base64.encodeToString(packed, Base64.NO_WRAP)).apply();
            java.util.Arrays.fill(packed, (byte) 0);
            java.util.Arrays.fill(encrypted, (byte) 0);
        } finally {
            java.util.Arrays.fill(plain, (byte) 0);
        }
    }

    public static void clearPassword(Context context) {
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(PREF_PASSWORD).apply();
    }

    public static String statusJson(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(PREF_ENABLED, false);
        int days = prefs.getInt(PREF_FREQUENCY, 1);
        long last = prefs.getLong(PREF_LAST_SUCCESS, 0L);
        long next = enabled ? (last > 0 ? last + TimeUnit.DAYS.toMillis(days)
                : System.currentTimeMillis() + TimeUnit.DAYS.toMillis(days)) : 0L;
        org.json.JSONObject json = new org.json.JSONObject();
        try {
            json.put("automaticEnabled", enabled);
            json.put("frequencyDays", days);
            json.put("lastBackupTime", last);
            json.put("nextBackupTime", next);
            json.put("lastBackupFile", prefs.getString(PREF_LAST_FILE, ""));
            json.put("lastError", prefs.getString(PREF_LAST_ERROR, ""));
            json.put("requiresAuthorization", prefs.getBoolean(PREF_REAUTH, false));
        } catch (org.json.JSONException ignored) { }
        return json.toString();
    }

    @NonNull
    @Override
    public Result doWork() {
        Context app = getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(PREF_ENABLED, false)) return Result.success();

        boolean linked = app.getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean("drive_linked", false);
        if (!linked) {
            saveError(prefs, "Connect Google Drive again to resume automatic cloud backups.", true);
            return Result.success();
        }

        char[] password = null;
        File archive = null;
        DriveBackupClient client = null;
        try {
            password = decryptPassword(app, prefs.getString(PREF_PASSWORD, null));
            if (password == null || password.length < 10) {
                saveError(prefs, "Set a Drive backup password in Trendit Settings.", false);
                return Result.success();
            }

            AuthorizationRequest request = AuthorizationRequest.builder()
                    .setRequestedScopes(Collections.singletonList(new Scope(DRIVE_SCOPE)))
                    .build();
            AuthorizationResult authorization = Tasks.await(
                    Identity.getAuthorizationClient(app).authorize(request),
                    45, TimeUnit.SECONDS
            );
            if (authorization.hasResolution()) {
                saveError(prefs, "Google Drive needs you to reconnect. Open Trendit Settings and reconnect Drive.", true);
                return Result.success();
            }
            String token = authorization.getAccessToken();
            if (token == null || token.isEmpty()) {
                saveError(prefs, "Google did not provide a usable Drive session. Reconnect Drive in Settings.", true);
                return Result.success();
            }

            TrenditStoragePaths.initialize(app);
            String name = "trendit-drive-auto-" + System.currentTimeMillis() + ".trnd";
            archive = new File(TrenditStoragePaths.backups(app), name);
            BackupEngine.createBackup(TrenditStoragePaths.data(app), archive, password);

            client = new DriveBackupClient(app);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<Exception> uploadError = new AtomicReference<>();
            client.uploadBackup(token, archive, name, new DriveBackupClient.Callback<DriveBackupClient.BackupFile>() {
                @Override public void onSuccess(DriveBackupClient.BackupFile file) { latch.countDown(); }
                @Override public void onError(Exception error) { uploadError.set(error); latch.countDown(); }
            });

            if (!latch.await(150, TimeUnit.SECONDS)) {
                throw new Exception("Google Drive upload timed out.");
            }
            if (uploadError.get() != null) throw uploadError.get();

            prefs.edit()
                    .putLong(PREF_LAST_SUCCESS, System.currentTimeMillis())
                    .putString(PREF_LAST_FILE, name)
                    .putString(PREF_LAST_ERROR, "")
                    .putBoolean(PREF_REAUTH, false)
                    .apply();
            return Result.success();
        } catch (Exception error) {
            Log.e(TAG, "Automatic Google Drive backup failed.", error);
            String message = error.getMessage() == null ? "Automatic Google Drive backup failed." : error.getMessage();
            boolean authError = message.contains("401") || message.contains("403")
                    || message.toLowerCase().contains("unauthorized");
            saveError(prefs, message, authError);
            return authError ? Result.success() : Result.retry();
        } finally {
            if (password != null) java.util.Arrays.fill(password, '\0');
            if (client != null) client.shutdown();
            // Keep the encrypted archive locally for visibility and manual recovery.
        }
    }

    private static void saveError(SharedPreferences prefs, String error, boolean requiresAuth) {
        prefs.edit().putString(PREF_LAST_ERROR, error == null ? "Backup failed." : error)
                .putBoolean(PREF_REAUTH, requiresAuth).apply();
    }

    private static char[] decryptPassword(Context context, String encoded) throws Exception {
        if (encoded == null || encoded.isEmpty()) return null;
        byte[] packed = Base64.decode(encoded, Base64.NO_WRAP);
        if (packed.length <= 12) throw new Exception("Stored Drive backup password is invalid.");
        byte[] iv = java.util.Arrays.copyOfRange(packed, 0, 12);
        byte[] ciphertext = java.util.Arrays.copyOfRange(packed, 12, packed.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
            byte[] plain = cipher.doFinal(ciphertext);
            try {
                return new String(plain, StandardCharsets.UTF_8).toCharArray();
            } finally {
                java.util.Arrays.fill(plain, (byte) 0);
            }
        } finally {
            java.util.Arrays.fill(packed, (byte) 0);
            java.util.Arrays.fill(iv, (byte) 0);
            java.util.Arrays.fill(ciphertext, (byte) 0);
        }
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry entry = keyStore.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
            throw new Exception("Drive backup password key is invalid.");
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
