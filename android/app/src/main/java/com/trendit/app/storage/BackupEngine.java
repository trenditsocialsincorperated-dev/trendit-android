package com.trendit.app.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

public final class BackupEngine {
    private static final String TAG = "TrenditBackup";

    private static final byte[] PORTABLE_MAGIC =
            new byte[] {'T','R','N','D','B','K','U','P'};
    private static final byte[] AUTO_MAGIC =
            new byte[] {'T','R','N','D','A','U','T','O','1'};

    private static final int VERSION = 1;
    private static final int PBKDF2_ITERATIONS = 310000;
    private static final int KEY_SIZE = 256;
    private static final int SALT_SIZE = 16;
    private static final int IV_SIZE = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MIN_PASSWORD_LENGTH = 10;

    private static final int MAX_ENTRIES = 10000;
    private static final long MAX_ENTRY_SIZE = 512L * 1024L * 1024L;
    private static final long MAX_TOTAL_SIZE = 2L * 1024L * 1024L * 1024L;

    static final String PREFS = "trendit_backup_preferences";
    static final String PREF_ENABLED = "automatic_enabled";
    static final String PREF_FREQUENCY = "frequency_days";
    static final String PREF_LAST_BACKUP = "last_backup_time";
    static final String PREF_LAST_FILE = "last_backup_file";

    private static final String AUTO_KEY_ALIAS = "trendit_auto_backup_key_v1";

    private BackupEngine() {}

    public static void initialize(Context context) {
        if (context == null) throw new IllegalArgumentException("Context is required.");
        try {
            TrenditStoragePaths.initialize(context.getApplicationContext());
            ensureAutomaticKey();
        } catch (Exception error) {
            Log.e(TAG, "Could not initialize encrypted storage.", error);
        }
    }

    public static void scheduleFromPreferences(Context context) {
        BackupWorker.scheduleFromPreferences(context.getApplicationContext());
    }

    /** Portable password-protected backup. Existing TRNDBKUP v1 files remain compatible. */
    public static void createBackup(File sourceDirectory, File destination, char[] password)
            throws Exception {
        validatePassword(password);
        validateSourceAndDestination(sourceDirectory, destination);

        File output = destination.getCanonicalFile();
        File parent = output.getParentFile();
        if (parent == null) throw new IOException("Invalid backup destination.");
        ensureDirectory(parent);

        byte[] salt = randomBytes(SALT_SIZE);
        byte[] iv = randomBytes(IV_SIZE);
        File temporary = new File(parent, output.getName() + ".tmp");

        try {
            SecretKey key = derivePasswordKey(password, salt, PBKDF2_ITERATIONS);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));

            try (FileOutputStream fileOut = new FileOutputStream(temporary);
                 BufferedOutputStream buffered = new BufferedOutputStream(fileOut);
                 DataOutputStream header = new DataOutputStream(buffered)) {
                header.write(PORTABLE_MAGIC);
                header.writeInt(VERSION);
                header.writeInt(PBKDF2_ITERATIONS);
                header.write(salt);
                header.write(iv);
                header.flush();

                try (CipherOutputStream encrypted = new CipherOutputStream(header, cipher);
                     ZipOutputStream zip = new ZipOutputStream(encrypted)) {
                    addDirectoryToZip(sourceDirectory.getCanonicalFile(),
                            sourceDirectory.getCanonicalFile(), zip);
                    zip.finish();
                }
            }

            replaceFile(temporary, output);
        } finally {
            deleteQuietly(temporary);
            java.util.Arrays.fill(salt, (byte) 0);
            java.util.Arrays.fill(iv, (byte) 0);
        }
    }

    /** Creates a device-bound automatic backup using a non-exportable Android Keystore key. */
    public static File createAutomaticBackup(Context context) throws Exception {
        Context app = context.getApplicationContext();
        TrenditStoragePaths.initialize(app);

        File source = TrenditStoragePaths.data(app);
        File backupDirectory = TrenditStoragePaths.backups(app);
        ensureDirectory(backupDirectory);

        String name = "trendit-auto-" + System.currentTimeMillis() + ".tbackup";
        File destination = new File(backupDirectory, name);
        File temporary = new File(backupDirectory, name + ".tmp");
        byte[] iv;

        try {
            SecretKey key = ensureAutomaticKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            iv = cipher.getIV();

            try (FileOutputStream fileOut = new FileOutputStream(temporary);
                 BufferedOutputStream buffered = new BufferedOutputStream(fileOut);
                 DataOutputStream header = new DataOutputStream(buffered)) {
                header.write(AUTO_MAGIC);
                header.writeInt(VERSION);
                header.write(iv);
                header.flush();

                try (CipherOutputStream encrypted = new CipherOutputStream(header, cipher);
                     ZipOutputStream zip = new ZipOutputStream(encrypted)) {
                    addDirectoryToZip(source, source, zip);
                    zip.finish();
                }
            }

            replaceFile(temporary, destination);

            SharedPreferences preferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            preferences.edit()
                    .putLong(PREF_LAST_BACKUP, System.currentTimeMillis())
                    .putString(PREF_LAST_FILE, name)
                    .apply();

            retainNewestAutomaticBackups(backupDirectory, 5);
            return destination;
        } catch (Exception error) {
            deleteQuietly(temporary);
            throw error;
        }
    }

    public static void restoreBackup(Context context, File backupFile,
                                     File destinationDirectory, char[] password)
            throws Exception {
        validatePassword(password);
        File backup = backupFile.getCanonicalFile();
        File destination = destinationDirectory.getCanonicalFile();
        if (!backup.isFile()) throw new IOException("Backup file does not exist.");
        if (isInside(backup, destination)) {
            throw new IOException("Backup file cannot be inside the restore destination.");
        }

        File parent = destination.getParentFile();
        if (parent == null) throw new IOException("Invalid restore destination.");
        ensureDirectory(parent);

        File zipTemporary = File.createTempFile("trendit-portable-restore-", ".zip",
                context.getApplicationContext().getCacheDir());
        File staging = new File(parent, destination.getName() + ".restore-staging");
        File previous = new File(parent, destination.getName() + ".restore-previous");
        deleteRecursively(staging);
        deleteRecursively(previous);

        try {
            decryptPortableToZip(backup, zipTemporary, password);
            if (!staging.mkdirs()) throw new IOException("Could not create restore staging directory.");
            extractArchive(zipTemporary, staging);
            replaceDirectory(staging, destination, previous);
        } catch (Exception error) {
            deleteRecursively(staging);
            throw error;
        } finally {
            deleteQuietly(zipTemporary);
            // A failed rollback leaves this directory intact for manual recovery.
            if (destination.exists()) deleteRecursively(previous);
        }
    }

    public static void restoreAutomaticBackup(Context context, File backupFile,
                                               File destinationDirectory) throws Exception {
        File backup = backupFile.getCanonicalFile();
        File destination = destinationDirectory.getCanonicalFile();
        if (!backup.isFile()) throw new IOException("Automatic backup file does not exist.");

        File parent = destination.getParentFile();
        if (parent == null) throw new IOException("Invalid restore destination.");
        ensureDirectory(parent);

        File zipTemporary = File.createTempFile("trendit-auto-restore-", ".zip",
                context.getApplicationContext().getCacheDir());
        File staging = new File(parent, destination.getName() + ".auto-restore-staging");
        File previous = new File(parent, destination.getName() + ".auto-restore-previous");
        deleteRecursively(staging);
        deleteRecursively(previous);

        try {
            decryptAutomaticToZip(context.getApplicationContext(), backup, zipTemporary);
            if (!staging.mkdirs()) throw new IOException("Could not create restore staging directory.");
            extractArchive(zipTemporary, staging);
            replaceDirectory(staging, destination, previous);
        } catch (Exception error) {
            deleteRecursively(staging);
            throw error;
        } finally {
            deleteQuietly(zipTemporary);
            if (destination.exists()) deleteRecursively(previous);
        }
    }

    private static void decryptPortableToZip(File backup, File zipDestination, char[] password)
            throws Exception {
        try (FileInputStream fileIn = new FileInputStream(backup);
             BufferedInputStream buffered = new BufferedInputStream(fileIn);
             DataInputStream header = new DataInputStream(buffered)) {
            byte[] magic = new byte[PORTABLE_MAGIC.length];
            header.readFully(magic);
            if (!java.util.Arrays.equals(magic, PORTABLE_MAGIC)) {
                throw new IOException("This is not a Trendit password backup.");
            }

            int version = header.readInt();
            int iterations = header.readInt();
            if (version != VERSION) throw new IOException("Unsupported backup version.");
            if (iterations < 100000 || iterations > 1000000) {
                throw new IOException("Invalid backup encryption settings.");
            }

            byte[] salt = new byte[SALT_SIZE];
            byte[] iv = new byte[IV_SIZE];
            header.readFully(salt);
            header.readFully(iv);

            SecretKey key = derivePasswordKey(password, salt, iterations);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));

            try (CipherInputStream decrypted = new CipherInputStream(header, cipher);
                 FileOutputStream zipOut = new FileOutputStream(zipDestination)) {
                copy(decrypted, zipOut); // Reads through EOF so the GCM tag is verified.
            } catch (IOException error) {
                if (hasBadTagCause(error)) {
                    throw new IOException("Incorrect password or damaged backup file.", error);
                }
                throw error;
            }
        } catch (AEADBadTagException error) {
            throw new IOException("Incorrect password or damaged backup file.", error);
        }
    }

    private static void decryptAutomaticToZip(Context context, File backup, File zipDestination)
            throws Exception {
        try (FileInputStream fileIn = new FileInputStream(backup);
             BufferedInputStream buffered = new BufferedInputStream(fileIn);
             DataInputStream header = new DataInputStream(buffered)) {
            byte[] magic = new byte[AUTO_MAGIC.length];
            header.readFully(magic);
            if (!java.util.Arrays.equals(magic, AUTO_MAGIC)) {
                throw new IOException("This is not a Trendit automatic backup.");
            }
            if (header.readInt() != VERSION) throw new IOException("Unsupported automatic backup version.");

            byte[] iv = new byte[IV_SIZE];
            header.readFully(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, ensureAutomaticKey(),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));

            try (CipherInputStream decrypted = new CipherInputStream(header, cipher);
                 FileOutputStream zipOut = new FileOutputStream(zipDestination)) {
                copy(decrypted, zipOut);
            } catch (IOException error) {
                if (hasBadTagCause(error)) {
                    throw new IOException("Automatic backup is damaged or belongs to another device.", error);
                }
                throw error;
            }
        }
    }

    private static SecretKey ensureAutomaticKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(AUTO_KEY_ALIAS)) {
            KeyStore.Entry entry = keyStore.getEntry(AUTO_KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
            throw new GeneralSecurityException("Automatic backup key has an unexpected type.");
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                AUTO_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }

    private static SecretKey derivePasswordKey(char[] password, byte[] salt, int iterations)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_SIZE);
        try {
            byte[] encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(encoded, "AES");
            } finally {
                java.util.Arrays.fill(encoded, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }

    private static void validatePassword(char[] password) throws IOException {
        if (password == null || password.length < MIN_PASSWORD_LENGTH) {
            throw new IOException("Backup password must contain at least 10 characters.");
        }
    }

    private static void validateSourceAndDestination(File source, File destination)
            throws IOException {
        if (source == null || destination == null) {
            throw new IOException("Backup source or destination is missing.");
        }
        File canonicalSource = source.getCanonicalFile();
        File canonicalDestination = destination.getCanonicalFile();
        if (!canonicalSource.isDirectory()) throw new IOException("Backup source directory does not exist.");
        if (isInside(canonicalDestination, canonicalSource)) {
            throw new IOException("Backup destination cannot be inside the source directory.");
        }
    }

    private static void zipDirectory(File source, File zipFile) throws Exception {
        try (FileOutputStream fileOut = new FileOutputStream(zipFile);
             ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(fileOut))) {
            addDirectoryToZip(source, source, zip);
            zip.finish();
        }
    }

    private static void addDirectoryToZip(File root, File current, ZipOutputStream zip)
            throws Exception {
        File[] files = current.listFiles();
        if (files == null) throw new IOException("Could not read backup source directory.");

        for (File file : files) {
            StructStat stat;
            try {
                stat = Os.lstat(file.getAbsolutePath());
            } catch (ErrnoException error) {
                throw new IOException("Could not inspect backup source item.", error);
            }
            if (OsConstants.S_ISLNK(stat.st_mode)) {
                throw new IOException("Symbolic links are not supported in backups.");
            }

            String relative = root.toURI().relativize(file.toURI()).getPath();
            if (relative.isEmpty()) continue;

            if (file.isDirectory()) {
                ZipEntry directoryEntry = new ZipEntry(
                        relative.endsWith("/") ? relative : relative + "/");
                zip.putNextEntry(directoryEntry);
                zip.closeEntry();
                addDirectoryToZip(root, file, zip);
            } else if (file.isFile()) {
                zip.putNextEntry(new ZipEntry(relative));
                try (FileInputStream input = new FileInputStream(file)) {
                    copy(input, zip);
                }
                zip.closeEntry();
            }
        }
    }

    private static void extractArchive(File zipFile, File destination) throws IOException {
        File root = destination.getCanonicalFile();
        String rootPath = root.getPath() + File.separator;
        Set<String> seen = new HashSet<>();
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0;
        int count = 0;

        try (ZipInputStream zip = new ZipInputStream(
                new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) throw new IOException("Backup contains too many files.");
                String name = entry.getName();
                if (name == null || name.trim().isEmpty() || name.startsWith("/")
                        || name.startsWith("\\") || name.contains("\\")
                        || name.matches("^[A-Za-z]:.*")) {
                    throw new IOException("Invalid backup entry path.");
                }
                for (String segment : name.split("/")) {
                    if ("..".equals(segment) || ".".equals(segment)) {
                        throw new IOException("Unsafe backup entry path.");
                    }
                }
                if (!seen.add(name)) throw new IOException("Backup contains duplicate entries.");

                File output = new File(root, name).getCanonicalFile();
                String outputPath = output.getPath();
                if (!outputPath.equals(root.getPath()) && !outputPath.startsWith(rootPath)) {
                    throw new IOException("Backup entry escapes restore directory.");
                }

                if (entry.isDirectory()) {
                    ensureDirectory(output);
                    zip.closeEntry();
                    continue;
                }

                File parent = output.getParentFile();
                if (parent == null) throw new IOException("Invalid restore path.");
                ensureDirectory(parent);

                long entryBytes = 0;
                try (FileOutputStream fileOut = new FileOutputStream(output)) {
                    int read;
                    while ((read = zip.read(buffer)) != -1) {
                        entryBytes += read;
                        total += read;
                        if (entryBytes > MAX_ENTRY_SIZE) throw new IOException("Backup file exceeds size limit.");
                        if (total > MAX_TOTAL_SIZE) throw new IOException("Backup exceeds total size limit.");
                        fileOut.write(buffer, 0, read);
                    }
                }
                zip.closeEntry();
            }
        }
    }

    private static void replaceFile(File temporary, File destination) throws IOException {
        File previous = new File(destination.getParentFile(), destination.getName() + ".previous");
        deleteQuietly(previous);
        boolean hadPrevious = destination.exists();
        if (hadPrevious && !destination.renameTo(previous)) {
            throw new IOException("Could not preserve the previous backup.");
        }
        if (!temporary.renameTo(destination)) {
            if (hadPrevious && !previous.renameTo(destination)) {
                Log.e(TAG, "Could not roll back previous backup after replacement failure.");
            }
            throw new IOException("Could not finalize backup file.");
        }
        deleteQuietly(previous);
    }

    private static void replaceDirectory(File staging, File destination, File previous)
            throws IOException {
        boolean hadPrevious = destination.exists();
        if (hadPrevious && !destination.renameTo(previous)) {
            throw new IOException("Could not preserve existing restore data.");
        }
        if (!staging.renameTo(destination)) {
            if (hadPrevious && !previous.renameTo(destination)) {
                Log.e(TAG, "Restore rollback failed; previous data remains at " + previous);
            }
            throw new IOException("Could not finalize restored data.");
        }
        deleteRecursively(previous);
    }

    private static void retainNewestAutomaticBackups(File directory, int keep) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".tbackup"));
        if (files == null || files.length <= keep) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = keep; i < files.length; i++) deleteQuietly(files[i]);
    }

    private static void copy(java.io.InputStream input, java.io.OutputStream output)
            throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (directory == null) throw new IOException("Directory path is invalid.");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Could not create directory: " + directory);
        }
    }

    private static boolean isInside(File candidate, File directory) throws IOException {
        String candidatePath = candidate.getCanonicalPath();
        String directoryPath = directory.getCanonicalPath();
        return candidatePath.equals(directoryPath)
                || candidatePath.startsWith(directoryPath + File.separator);
    }

    private static byte[] randomBytes(int size) {
        byte[] value = new byte[size];
        new SecureRandom().nextBytes(value);
        return value;
    }

    private static boolean hasBadTagCause(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof AEADBadTagException) return true;
        }
        return false;
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "Could not delete temporary item: " + file);
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        if (!file.delete()) Log.w(TAG, "Could not delete: " + file);
    }
}
