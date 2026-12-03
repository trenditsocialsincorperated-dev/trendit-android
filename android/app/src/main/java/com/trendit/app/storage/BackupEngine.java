package com.trendit.app.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.Build;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.CipherOutputStream;

public final class BackupEngine {
    static final String PREFS = "trendit_backup_preferences";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_INTERVAL_DAYS = "interval_days";
    static final String KEY_LAST_BACKUP = "last_backup_at";
    static final String KEY_LAST_FILE = "last_backup_file";
    static final String KEY_ALIAS = "trendit_local_archive_key";
    static final String UNIQUE_WORK = "trendit-automatic-encrypted-backup";

    private BackupEngine() {}

    public static File getRoot(Context context) {
        if (Build.VERSION.SDK_INT < 29) {
            File legacyRoot = context.getExternalFilesDir(null);
            return new File(legacyRoot == null ? context.getFilesDir() : legacyRoot, "Trendit");
        }
        return new File(Environment.getExternalStorageDirectory(),
            "Android/media/" + context.getPackageName() + "/Trendit");
    }

    public static File getDatabaseDirectory(Context context) {
        return new File(getRoot(context), "Databases");
    }

    public static File getBackupDirectory(Context context) {
        return new File(getRoot(context), "Backups");
    }

    public static File getMediaDirectory(Context context) {
        return new File(getRoot(context), "Media");
    }

    public static void initialize(Context context) {
        ensureDirectory(getDatabaseDirectory(context));
        ensureDirectory(getBackupDirectory(context));
        ensureDirectory(new File(getMediaDirectory(context), "Images"));
        ensureDirectory(new File(getMediaDirectory(context), "Videos"));
        ensureDirectory(new File(getMediaDirectory(context), "Documents"));
        ensureDirectory(new File(getMediaDirectory(context), "Voice Notes"));
        ensureDirectory(new File(getMediaDirectory(context), "Stickers"));
        ensureDirectory(new File(getMediaDirectory(context), "Private Attachments"));
        ensureDirectory(new File(getRoot(context), "Profile/Avatars"));
        ensureDirectory(new File(getRoot(context), "Profile/Cache"));
        getOrCreateKey();
        SharedPreferences prefs = preferences(context);
        if (!prefs.contains(KEY_ENABLED)) {
            prefs.edit().putBoolean(KEY_ENABLED, true).putInt(KEY_INTERVAL_DAYS, 1).apply();
        }
    }

    private static void ensureDirectory(File directory) {
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IllegalStateException("Unable to create Trendit storage directory: " + directory);
        }
    }

    public static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void scheduleFromPreferences(Context context) {
        SharedPreferences prefs = preferences(context);
        if (!prefs.getBoolean(KEY_ENABLED, true)) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK);
            return;
        }
        schedule(context, prefs.getInt(KEY_INTERVAL_DAYS, 1));
    }

    public static void schedule(Context context, int days) {
        long interval = Math.max(1, Math.min(days, 90));
        Constraints constraints = new Constraints.Builder()
            .setRequiresStorageNotLow(true).build();
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
            BackupWorker.class, interval, TimeUnit.DAYS
        ).setConstraints(constraints).build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_WORK, ExistingPeriodicWorkPolicy.UPDATE, request);
    }

    public static void runNow(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(BackupWorker.class).build();
        WorkManager.getInstance(context).enqueueUniqueWork(
            "trendit-manual-encrypted-backup", ExistingWorkPolicy.REPLACE, request);
    }

    public static String archiveThread(Context context, String threadId, String json) throws Exception {
        initialize(context);
        String safeId = sha256(threadId == null ? "unknown" : threadId);
        File target = new File(getDatabaseDirectory(context), "thread_" + safeId + ".tdb.enc");
        encryptBytes(json.getBytes("UTF-8"), target);
        return target.getAbsolutePath();
    }

    public static File createBackup(Context context) throws Exception {
        initialize(context);
        File databaseDir = getDatabaseDirectory(context);
        File backupDir = getBackupDirectory(context);
        File tempZip = new File(context.getCacheDir(), "trendit-backup-staging.zip");
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(tempZip));
        addDirectoryToZip(databaseDir, databaseDir, zip);
        zip.close();

        String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(new java.util.Date());
        File encryptedBackup = new File(backupDir, "trendit_backup_" + stamp + ".tbackup");
        encryptFile(tempZip, encryptedBackup);
        tempZip.delete();

        preferences(context).edit()
            .putLong(KEY_LAST_BACKUP, System.currentTimeMillis())
            .putString(KEY_LAST_FILE, encryptedBackup.getName()).apply();
        pruneOldBackups(backupDir, 5);
        return encryptedBackup;
    }


    private static void encryptFile(File source, File destination) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] iv = cipher.getIV();
        File temp = new File(destination.getParentFile(), destination.getName() + ".tmp");
        FileOutputStream raw = new FileOutputStream(temp);
        raw.write(new byte[] {'T','R','N','1'});
        raw.write(iv);
        CipherOutputStream encrypted = new CipherOutputStream(raw, cipher);
        FileInputStream input = new FileInputStream(source);
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) encrypted.write(buffer, 0, count);
        input.close();
        encrypted.close();
        if (!temp.renameTo(destination)) {
            temp.delete();
            throw new IOException("Unable to commit encrypted backup.");
        }
    }

    private static void addDirectoryToZip(File root, File current, ZipOutputStream zip) throws IOException {
        File[] files = current.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                addDirectoryToZip(root, file, zip);
            } else if (file.isFile() && file.getName().endsWith(".enc")) {
                String path = root.toURI().relativize(file.toURI()).getPath();
                zip.putNextEntry(new ZipEntry(path));
                FileInputStream in = new FileInputStream(file);
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) zip.write(buffer, 0, read);
                in.close();
                zip.closeEntry();
            }
        }
    }

    private static void pruneOldBackups(File directory, int keep) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".tbackup"));
        if (files == null || files.length <= keep) return;
        List<File> sorted = new ArrayList<>();
        Collections.addAll(sorted, files);
        Collections.sort(sorted, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = keep; i < sorted.size(); i++) sorted.get(i).delete();
    }

    static void encryptBytes(byte[] plain, File destination) throws Exception {
        SecretKey key = getOrCreateKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(plain);
        File temp = new File(destination.getParentFile(), destination.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(temp);
        out.write(new byte[] {'T','R','N','1'});
        out.write(iv);
        out.write(encrypted);
        out.flush();
        out.getFD().sync();
        out.close();
        if (destination.exists() && !destination.delete()) throw new IOException("Unable to replace encrypted archive.");
        if (!temp.renameTo(destination)) throw new IOException("Unable to commit encrypted archive.");
    }

    private static SecretKey getOrCreateKey() {
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) {
                return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
            }
            KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            android.security.keystore.KeyGenParameterSpec spec =
                new android.security.keystore.KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    android.security.keystore.KeyProperties.PURPOSE_ENCRYPT |
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build();
            generator.init(spec);
            return generator.generateKey();
        } catch (Exception error) {
            throw new IllegalStateException("Trendit could not initialise secure local encryption.", error);
        }
    }

    private static String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes("UTF-8"));
        StringBuilder result = new StringBuilder();
        for (byte b : digest) result.append(String.format(java.util.Locale.US, "%02x", b));
        return result.toString();
    }

}
