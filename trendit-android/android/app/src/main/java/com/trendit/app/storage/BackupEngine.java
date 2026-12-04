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
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.security.SecureRandom;
import java.util.zip.ZipInputStream;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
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


    public static String cachePrivateAttachment(Context context, String messageId, String url) throws Exception {
        initialize(context);
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://")))
            throw new IllegalArgumentException("A valid attachment URL is required.");
        String identity = sha256((messageId == null ? "" : messageId) + "|" + url);
        SharedPreferences prefs = preferences(context);
        String existing = prefs.getString("attachment_" + identity, null);
        if (existing != null && new File(existing).isFile()) return existing;
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setInstanceFollowRedirects(true);
        try {
            connection.connect();
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new IOException("Attachment download failed (HTTP " + status + ").");
            int declared = connection.getContentLength();
            if (declared > 100 * 1024 * 1024) throw new IOException("Private attachment exceeds the 100 MB local-cache limit.");
            File directory = new File(getMediaDirectory(context), "Private Attachments");
            ensureDirectory(directory);
            File encrypted = new File(directory, identity + ".tdm.enc");
            File temp = new File(directory, identity + ".tdm.enc.tmp");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            try (java.io.InputStream input = connection.getInputStream();
                 FileOutputStream raw = new FileOutputStream(temp)) {
                raw.write(new byte[] {'T','R','N','1'});
                raw.write(cipher.getIV());
                try (CipherOutputStream output = new CipherOutputStream(raw, cipher)) {
                    byte[] buffer = new byte[8192]; int n; long total = 0;
                    while ((n = input.read(buffer)) != -1) {
                        total += n;
                        if (total > 100L * 1024L * 1024L) throw new IOException("Private attachment exceeds the 100 MB local-cache limit.");
                        output.write(buffer, 0, n);
                    }
                }
            } catch (Exception error) {
                temp.delete();
                throw error;
            }
            if (encrypted.exists() && !encrypted.delete()) { temp.delete(); throw new IOException("Could not replace cached attachment."); }
            if (!temp.renameTo(encrypted)) { temp.delete(); throw new IOException("Could not commit encrypted attachment."); }
            prefs.edit().putString("attachment_" + identity, encrypted.getAbsolutePath()).apply();
            return encrypted.getAbsolutePath();
        } finally { connection.disconnect(); }
    }

    public static File createBackup(Context context) throws Exception {
        initialize(context);
        File databaseDir = getDatabaseDirectory(context);
        File backupDir = getBackupDirectory(context);
        File tempZip = new File(context.getCacheDir(), "trendit-backup-staging.zip");
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(tempZip)))) {
            addDirectoryToZip(databaseDir, databaseDir, "Databases", zip);
            File privateMedia = new File(getMediaDirectory(context), "Private Attachments");
            addDirectoryToZip(privateMedia, privateMedia, "Media/Private Attachments", zip);
        }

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



    /**
     * Portable, password-protected export. Unlike the automatic device backup,
     * this archive can be opened on another Android installation with the password.
     */
    public static File createPortableBackup(Context context, String password) throws Exception {
        if (password == null || password.length() < 10) {
            throw new IllegalArgumentException("Use a backup password of at least 10 characters.");
        }
        initialize(context);
        File zipFile = new File(context.getCacheDir(), "trendit-portable-stage.zip");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile)))) {
                File databaseDir = getDatabaseDirectory(context);
                addDecryptedDirectoryToZip(databaseDir, databaseDir, "Databases", zip);
                File privateMedia = new File(getMediaDirectory(context), "Private Attachments");
                addDecryptedDirectoryToZip(privateMedia, privateMedia, "Media/Private Attachments", zip);
            }
        } catch (Exception error) {
            zipFile.delete();
            throw error;
        }
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        SecretKeySpec key = derivePortableKey(password, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new javax.crypto.spec.GCMParameterSpec(128, iv));
        File output = new File(getBackupDirectory(context),
            "trendit_portable_" + System.currentTimeMillis() + ".tbackup");
        File temp = new File(output.getParentFile(), output.getName() + ".tmp");
        try (FileOutputStream raw = new FileOutputStream(temp);
             javax.crypto.CipherOutputStream encrypted = new javax.crypto.CipherOutputStream(raw, cipher);
             FileInputStream input = new FileInputStream(zipFile)) {
            raw.write(new byte[] {'T','D','B','2'});
            raw.write(salt);
            raw.write(iv);
            byte[] buffer = new byte[8192];
            int n;
            while ((n = input.read(buffer)) != -1) encrypted.write(buffer, 0, n);
        } finally {
            zipFile.delete();
        }
        if (!temp.renameTo(output)) {
            temp.delete();
            throw new IOException("Could not save the portable backup.");
        }
        pruneOldBackups(getBackupDirectory(context), 5);
        preferences(context).edit().putLong(KEY_LAST_BACKUP, System.currentTimeMillis())
            .putString(KEY_LAST_FILE, output.getName()).apply();
        return output;
    }

    public static boolean verifyPortableBackup(Context context, String password) throws Exception {
        File backup = latestPortableBackup(context);
        File staged = decryptPortableToTemp(context, backup, password);
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(staged)))) {
            ZipEntry entry;
            int count = 0;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || !isAllowedPortableEntry(name))
                    throw new IOException("Backup contains an invalid entry.");
                while (zip.read(buffer) != -1) { }
                if (++count > 10000) throw new IOException("Backup contains too many files.");
            }
            if (count == 0) throw new IOException("Backup contains no message archives.");
            return true;
        } finally { staged.delete(); }
    }

    public static void restorePortableBackup(Context context, String password) throws Exception {
        initialize(context);
        File backup = latestPortableBackup(context);
        File stagedZip = decryptPortableToTemp(context, backup, password);
        File staging = new File(context.getCacheDir(), "trendit-restore-staging");
        deleteTree(staging);
        ensureDirectory(staging);
        long total = 0;
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(stagedZip)))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || !isAllowedPortableEntry(name))
                    throw new IOException("Backup contains an unsafe file path.");
                File target = new File(staging, name).getCanonicalFile();
                if (!target.getPath().startsWith(staging.getCanonicalPath() + File.separator))
                    throw new IOException("Backup contains an unsafe file path.");
                File parent = target.getParentFile();
                ensureDirectory(parent);
                try (FileOutputStream out = new FileOutputStream(target)) {
                    int n;
                    while ((n = zip.read(buffer)) != -1) {
                        total += n;
                        if (total > 512L * 1024L * 1024L) throw new IOException("Backup exceeds the 512 MB restore limit.");
                        out.write(buffer, 0, n);
                    }
                }
                if (++count > 10000) throw new IOException("Backup contains too many files.");
            }
            if (count == 0) throw new IOException("Backup contains no message archives.");
            // Commit only after the entire encrypted archive has authenticated and extracted.
            File root = getRoot(context);
            ensureDirectory(root);
            List<File> restored = new ArrayList<>();
            collectFiles(staging, staging, restored);
            for (File file : restored) {
                String relative = staging.toURI().relativize(file.toURI()).getPath();
                if (!(relative.endsWith(".tdb") || relative.endsWith(".tdm")))
                    throw new IOException("Backup contains an unsupported archive payload.");
                File destination = new File(root, relative + ".enc").getCanonicalFile();
                if (!destination.getPath().startsWith(root.getCanonicalPath() + File.separator))
                    throw new IOException("Restore target escaped Trendit storage.");
                ensureDirectory(destination.getParentFile());
                File temp = new File(destination.getParentFile(), destination.getName() + ".restore");
                encryptFile(file, temp);
                if (destination.exists() && !destination.delete()) { temp.delete(); throw new IOException("Could not replace an existing archive."); }
                if (!temp.renameTo(destination)) throw new IOException("Could not commit restored archive.");
            }
        } finally {
            stagedZip.delete();
            deleteTree(staging);
        }
    }

    private static File latestPortableBackup(Context context) throws IOException {
        File[] files = getBackupDirectory(context).listFiles((dir, name) ->
            name.startsWith("trendit_portable_") && name.endsWith(".tbackup"));
        if (files == null || files.length == 0) throw new IOException("No portable backup found in Trendit/Backups.");
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return files[0];
    }

    private static File decryptPortableToTemp(Context context, File backup, String password) throws Exception {
        if (password == null || password.length() < 10) throw new IllegalArgumentException("Backup password is required.");
        File temp = new File(context.getCacheDir(), "trendit-portable-verified.zip");
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(backup)))) {
            byte[] magic = new byte[4]; in.readFully(magic);
            if (magic[0] != 'T' || magic[1] != 'D' || magic[2] != 'B' || magic[3] != '2')
                throw new IOException("Unsupported backup format.");
            byte[] salt = new byte[16]; in.readFully(salt);
            byte[] iv = new byte[12]; in.readFully(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, derivePortableKey(password, salt),
                new javax.crypto.spec.GCMParameterSpec(128, iv));
            try (javax.crypto.CipherInputStream decrypted = new javax.crypto.CipherInputStream(in, cipher);
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[8192]; int n; long total = 0;
                while ((n = decrypted.read(buffer)) != -1) {
                    total += n;
                    if (total > 512L * 1024L * 1024L) throw new IOException("Backup exceeds the 512 MB limit.");
                    out.write(buffer, 0, n);
                }
            } catch (Exception error) {
                temp.delete();
                throw new IOException("Backup password is incorrect or the backup is damaged.", error);
            }
        }
        return temp;
    }

    private static SecretKeySpec derivePortableKey(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 250000, 256);
        try {
            return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded(), "AES");
        } finally { spec.clearPassword(); }
    }

    private static void copyFile(File source, File destination) throws IOException {
        try (FileInputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            out.getFD().sync();
        }
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) { File[] children = file.listFiles(); if (children != null) for (File child : children) deleteTree(child); }
        file.delete();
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

    private static void addDecryptedDirectoryToZip(File root, File current, String archivePrefix, ZipOutputStream zip) throws Exception {
        File[] files = current.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                addDecryptedDirectoryToZip(root, file, archivePrefix, zip);
            } else if (file.isFile() && file.getName().endsWith(".enc")) {
                String relative = root.toURI().relativize(file.toURI()).getPath();
                String plainName = relative.substring(0, relative.length() - 4);
                zip.putNextEntry(new ZipEntry(archivePrefix + (plainName.isEmpty() ? "" : "/" + plainName)));
                try (DataInputStream input = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
                    byte[] magic = new byte[4]; input.readFully(magic);
                    if (magic[0] != 'T' || magic[1] != 'R' || magic[2] != 'N' || magic[3] != '1')
                        throw new IOException("An encrypted local archive has an unsupported format.");
                    byte[] iv = new byte[12]; input.readFully(iv);
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new javax.crypto.spec.GCMParameterSpec(128, iv));
                    try (javax.crypto.CipherInputStream decrypted = new javax.crypto.CipherInputStream(input, cipher)) {
                        byte[] buffer = new byte[8192]; int n;
                        while ((n = decrypted.read(buffer)) != -1) zip.write(buffer, 0, n);
                    }
                }
                zip.closeEntry();
            }
        }
    }

    private static boolean isAllowedPortableEntry(String name) {
        if (name == null || name.startsWith("/") || name.contains("\\") || name.contains("..")) return false;
        boolean knownFolder = name.startsWith("Databases/") || name.startsWith("Media/Private Attachments/");
        return knownFolder && (name.endsWith(".tdb") || name.endsWith(".tdm"));
    }

    private static void addDirectoryToZip(File root, File current, String archivePrefix, ZipOutputStream zip) throws IOException {
        File[] files = current.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                addDirectoryToZip(root, file, archivePrefix, zip);
            } else if (file.isFile() && file.getName().endsWith(".enc")) {
                String relative = root.toURI().relativize(file.toURI()).getPath();
                zip.putNextEntry(new ZipEntry(archivePrefix + (relative.isEmpty() ? "" : "/" + relative)));
                try (FileInputStream in = new FileInputStream(file)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) != -1) zip.write(buffer, 0, read);
                }
                zip.closeEntry();
            }
        }
    }

    private static boolean isAllowedBackupEntry(String name) {
        if (name == null || name.startsWith("/") || name.contains("\\") || name.contains("..") || !name.endsWith(".enc")) return false;
        return name.startsWith("Databases/") || name.startsWith("Media/Private Attachments/");
    }

    private static void collectFiles(File base, File current, List<File> output) {
        File[] children = current.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectFiles(base, child, output);
            else if (child.isFile()) output.add(child);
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
