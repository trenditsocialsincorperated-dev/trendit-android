
package com.trendit.app.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

@CapacitorPlugin(name = "TrenditStorage")
public final class TrenditStoragePlugin extends Plugin {

    private static final String TAG = "TrenditStorage";

    private static final String PREFS = "trendit_backup_preferences";
    private static final String PREF_AUTO = "automatic_enabled";
    private static final String PREF_FREQUENCY = "frequency_days";
    private static final String PREF_LAST_BACKUP = "last_backup_time";

    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String ARCHIVE_KEY_ALIAS = "trendit_private_chat_archive_v1";

    private static final int GCM_TAG_BITS = 128;
    private static final int GCM_IV_BYTES = 12;

    private ExecutorService executor;

    private File sourceDirectory;
    private File backupDirectory;
    private File archiveDirectory;

    @Override
    public void load() {
        super.load();

        executor = Executors.newSingleThreadExecutor();

        try {
            initializeDirectories(getContext());
        } catch (Exception error) {
            Log.e(TAG, "Storage initialization failed.", error);
        }
    }

    private synchronized void initializeDirectories(Context context)
            throws Exception {

        File root = context.getFilesDir();

        sourceDirectory = new File(
                root,
                "trendit-backup-source"
        );

        backupDirectory = new File(
                root,
                "trendit-backups"
        );

        archiveDirectory = new File(
                sourceDirectory,
                "private-chat-archives"
        );

        createDirectory(sourceDirectory);
        createDirectory(backupDirectory);
        createDirectory(archiveDirectory);

        BackupEngine.initialize(context);
    }

    private void createDirectory(File directory) throws Exception {
        if (!directory.exists() && !directory.mkdirs()) {
            throw new Exception(
                    "Could not create directory: " + directory.getName()
            );
        }

        if (!directory.isDirectory()) {
            throw new Exception(
                    "Storage path is not a directory: " + directory.getName()
            );
        }
    }

    private void runAsync(
            PluginCall call,
            Runnable operation
    ) {
        if (executor == null || executor.isShutdown()) {
            call.reject("Trendit storage is not initialized.");
            return;
        }

        executor.execute(() -> {
            try {
                operation.run();
            } catch (Exception error) {
                Log.e(TAG, "Storage operation failed.", error);
                call.reject(
                        error.getMessage() == null
                                ? "Storage operation failed."
                                : error.getMessage(),
                        error
                );
            }
        });
    }

    @PluginMethod
    public void initializeTrenditStorage(PluginCall call) {
        runAsync(call, () -> {
            initializeDirectories(getContext());

            SharedPreferences preferences =
                    getContext().getSharedPreferences(
                            PREFS,
                            Context.MODE_PRIVATE
                    );

            int frequency = preferences.getInt(PREF_FREQUENCY, 1);
            boolean automatic = preferences.getBoolean(PREF_AUTO, true);

            JSObject result = new JSObject();
            result.put("automaticEnabled", automatic);
            result.put("frequencyDays", frequency);
            result.put(
                    "lastBackupTime",
                    preferences.getLong(PREF_LAST_BACKUP, 0L)
            );
            result.put(
                    "nextBackupTime",
                    calculateNextBackup(
                            preferences.getLong(PREF_LAST_BACKUP, 0L),
                            frequency,
                            automatic
                    )
            );
            result.put("storagePath", sourceDirectory.getAbsolutePath());
            result.put("backupCount", countBackupFiles());

            call.resolve(result);
        });
    }

    @PluginMethod
    public void isTrenditNativeStorageAvailable(PluginCall call) {
        JSObject result = new JSObject();
        result.put("available", true);
        call.resolve(result);
    }

    @PluginMethod
    public void updateTrenditBackupSettings(PluginCall call) {
        Boolean automatic = call.getBoolean("automaticEnabled");
        Integer frequency = call.getInt("frequencyDays");

        if (automatic == null) {
            call.reject("automaticEnabled is required.");
            return;
        }

        if (frequency == null
                || (frequency != 1
                && frequency != 7
                && frequency != 30
                && frequency != 90)) {
            call.reject("Backup frequency must be 1, 7, 30, or 90 days.");
            return;
        }

        SharedPreferences preferences =
                getContext().getSharedPreferences(
                        PREFS,
                        Context.MODE_PRIVATE
                );

        preferences.edit()
                .putBoolean(PREF_AUTO, automatic)
                .putInt(PREF_FREQUENCY, frequency)
                .apply();

        JSObject result = new JSObject();
        result.put("automaticEnabled", automatic);
        result.put("frequencyDays", frequency);
        result.put(
                "lastBackupTime",
                preferences.getLong(PREF_LAST_BACKUP, 0L)
        );
        result.put(
                "nextBackupTime",
                calculateNextBackup(
                        preferences.getLong(PREF_LAST_BACKUP, 0L),
                        frequency,
                        automatic
                )
        );
        result.put("storagePath", sourceDirectory.getAbsolutePath());
        result.put("backupCount", countBackupFiles());

        call.resolve(result);
    }

    @PluginMethod
    public void createLocalBackup(PluginCall call) {
        String password = call.getString("password");

        if (password == null || password.length() < 10) {
            call.reject("Backup password must contain at least 10 characters.");
            return;
        }

        runAsync(call, () -> {
            initializeDirectories(getContext());

            String fileName = "trendit-backup-" +
                    System.currentTimeMillis() + ".trnd";

            File destination = new File(backupDirectory, fileName);

            char[] passwordChars = password.toCharArray();

            try {
                BackupEngine.createBackup(
                        sourceDirectory,
                        destination,
                        passwordChars
                );
            } finally {
                java.util.Arrays.fill(passwordChars, '\0');
            }

            JSObject result = new JSObject();
            result.put("success", true);
            result.put("fileName", fileName);
            result.put("size", destination.length());
            result.put("createdTime", destination.lastModified());

            call.resolve(result);
        });
    }

    @PluginMethod
    public void restoreLocalBackup(PluginCall call) {
        String fileName = call.getString("fileName");
        String password = call.getString("password");

        if (fileName == null || password == null) {
            call.reject("Backup file name and password are required.");
            return;
        }

        if (!isSafeFileName(fileName)) {
            call.reject("Invalid backup file name.");
            return;
        }

        runAsync(call, () -> {
            File backup = new File(backupDirectory, fileName);

            if (!backup.exists() || !backup.isFile()) {
                throw new Exception("Backup file was not found.");
            }

            char[] passwordChars = password.toCharArray();

            try {
                BackupEngine.restoreBackup(
                        backup,
                        sourceDirectory,
                        passwordChars
                );
            } finally {
                java.util.Arrays.fill(passwordChars, '\0');
            }

            JSObject result = new JSObject();
            result.put("success", true);
            result.put("restored", true);

            call.resolve(result);
        });
    }

    @PluginMethod
    public void listLocalBackups(PluginCall call) {
        runAsync(call, () -> {
            JSArray backups = new JSArray();
            File[] files = backupDirectory.listFiles();

            if (files != null) {
                for (File file : files) {
                    if (!file.isFile()
                            || !file.getName().endsWith(".trnd")) {
                        continue;
                    }

                    JSObject item = new JSObject();
                    item.put("fileName", file.getName());
                    item.put("size", file.length());
                    item.put("createdTime", file.lastModified());

                    backups.put(item);
                }
            }

            JSObject result = new JSObject();
            result.put("backups", backups);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void deleteLocalBackup(PluginCall call) {
        String fileName = call.getString("fileName");

        if (!isSafeFileName(fileName)) {
            call.reject("Invalid backup file name.");
            return;
        }

        runAsync(call, () -> {
            File file = new File(backupDirectory, fileName);

            if (file.exists() && !file.delete()) {
                throw new Exception("Could not delete backup file.");
            }

            JSObject result = new JSObject();
            result.put("success", true);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void archiveThreadMessages(PluginCall call) {
        String threadId = call.getString("threadId");
        JSArray messages = call.getArray("messages");

        if (threadId == null || threadId.trim().isEmpty()) {
            call.reject("A thread ID is required.");
            return;
        }

        if (messages == null) {
            call.reject("Message data is required.");
            return;
        }

        runAsync(call, () -> {
            initializeDirectories(getContext());

            String fileName = sha256(threadId) + ".archive";
            File destination = new File(archiveDirectory, fileName);
            File temporary = new File(archiveDirectory, fileName + ".tmp");

            byte[] plainText = messages.toString()
                    .getBytes(StandardCharsets.UTF_8);

            try {
                SecretKey key = getOrCreateArchiveKey();

                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);

                byte[] iv = cipher.getIV();
                byte[] encrypted = cipher.doFinal(plainText);

                try (FileOutputStream output =
                             new FileOutputStream(temporary)) {

                    output.write(new byte[] {
                            'T', 'R', 'N', 'D', 'A', 'R', 'C', '1'
                    });

                    output.write(iv);
                    output.write(encrypted);
                    output.flush();
                    output.getFD().sync();
                }

                if (destination.exists() && !destination.delete()) {
                    throw new Exception("Could not replace previous chat archive.");
                }

                if (!temporary.renameTo(destination)) {
                    throw new Exception("Could not save encrypted chat archive.");
                }

            } finally {
                java.util.Arrays.fill(plainText, (byte) 0);
                if (temporary.exists()) {
                    temporary.delete();
                }
            }

            JSObject result = new JSObject();
            result.put("success", true);
            result.put("threadId", threadId);
            result.put("messageCount", messages.length());
            result.put("encrypted", true);

            call.resolve(result);
        });
    }

    private SecretKey getOrCreateArchiveKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
        keyStore.load(null);

        if (keyStore.containsAlias(ARCHIVE_KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry)
                    keyStore.getEntry(ARCHIVE_KEY_ALIAS, null))
                    .getSecretKey();
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                KEYSTORE_PROVIDER
        );

        KeyGenParameterSpec specification =
                new KeyGenParameterSpec.Builder(
                        ARCHIVE_KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT
                                | KeyProperties.PURPOSE_DECRYPT
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        KeyProperties.ENCRYPTION_PADDING_NONE
                )
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();

        generator.init(specification);
        return generator.generateKey();
    }

    private String sha256(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");

        byte[] hash = digest.digest(
                value.getBytes(StandardCharsets.UTF_8)
        );

        StringBuilder output = new StringBuilder();

        for (byte item : hash) {
            output.append(String.format(Locale.US, "%02x", item & 0xff));
        }

        return output.toString();
    }

    private boolean isSafeFileName(String fileName) {
        return fileName != null
                && !fileName.trim().isEmpty()
                && fileName.matches("[A-Za-z0-9._-]+")
                && !fileName.contains("..");
    }

    private int countBackupFiles() {
        if (backupDirectory == null) {
            return 0;
        }

        File[] files = backupDirectory.listFiles();

        if (files == null) {
            return 0;
        }

        int count = 0;

        for (File file : files) {
            if (file.isFile() && file.getName().endsWith(".trnd")) {
                count++;
            }
        }

        return count;
    }

    private long calculateNextBackup(
            long lastBackupTime,
            int frequencyDays,
            boolean automaticEnabled
    ) {
        if (!automaticEnabled) {
            return 0L;
        }

        long interval = frequencyDays * 24L * 60L * 60L * 1000L;

        if (lastBackupTime <= 0L) {
            return System.currentTimeMillis();
        }

        return lastBackupTime + interval;
    }

    @Override
    protected void handleOnDestroy() {
        super.handleOnDestroy();

        if (executor != null) {
            executor.shutdown();
        }
    }
}
