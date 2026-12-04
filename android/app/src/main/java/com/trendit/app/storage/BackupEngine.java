
package com.trendit.app.storage;

import android.content.Context;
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
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CipherInputStream;
import java.util.zip.CipherOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

public final class BackupEngine {

    private static final String TAG = "TrenditBackup";

    private static final byte[] MAGIC = new byte[] {
            'T', 'R', 'N', 'D', 'B', 'K', 'U', 'P'
    };

    private static final int VERSION = 1;
    private static final int ITERATIONS = 310000;
    private static final int KEY_SIZE = 256;
    private static final int SALT_SIZE = 16;
    private static final int IV_SIZE = 12;
    private static final int TAG_SIZE = 128;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MIN_PASSWORD_LENGTH = 10;

    private static final int MAX_ENTRIES = 10000;
    private static final long MAX_ENTRY_SIZE = 512L * 1024L * 1024L;
    private static final long MAX_TOTAL_SIZE = 2L * 1024L * 1024L * 1024L;

    private BackupEngine() {}

    public static void initialize(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Context is required.");
        }

        File backupDirectory = new File(
                context.getFilesDir(),
                "trendit-backups"
        );

        if (!backupDirectory.exists() && !backupDirectory.mkdirs()) {
            Log.e(TAG, "Could not create backup directory.");
        }
    }

    /**
     * Creates a portable password-protected backup.
     *
     * Version 1 format:
     * MAGIC | VERSION | ITERATIONS | SALT | IV | AES-GCM encrypted ZIP
     */
    public static void createBackup(
            File sourceDirectory,
            File destination,
            char[] password
    ) throws Exception {

        validatePassword(password);

        if (sourceDirectory == null || destination == null) {
            throw new IOException("Backup source or destination is missing.");
        }

        File source = sourceDirectory.getCanonicalFile();
        File output = destination.getCanonicalFile();

        if (!source.exists() || !source.isDirectory()) {
            throw new IOException("Backup source directory does not exist.");
        }

        if (isInside(output, source)) {
            throw new IOException(
                    "Backup destination cannot be inside the source directory."
            );
        }

        File parent = output.getParentFile();

        if (parent == null) {
            throw new IOException("Invalid backup destination.");
        }

        if (!parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create backup directory.");
        }

        byte[] salt = randomBytes(SALT_SIZE);
        byte[] iv = randomBytes(IV_SIZE);

        File temporary = new File(
                parent,
                output.getName() + ".tmp"
        );

        try {
            SecretKey key = deriveKey(password, salt, ITERATIONS);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    key,
                    new GCMParameterSpec(TAG_SIZE, iv)
            );

            try (
                    FileOutputStream fileOutput =
                            new FileOutputStream(temporary);

                    BufferedOutputStream bufferedOutput =
                            new BufferedOutputStream(fileOutput);

                    DataOutputStream header =
                            new DataOutputStream(bufferedOutput)
            ) {
                header.write(MAGIC);
                header.writeInt(VERSION);
                header.writeInt(ITERATIONS);
                header.write(salt);
                header.write(iv);
                header.flush();

                try (
                        CipherOutputStream encrypted =
                                new CipherOutputStream(header, cipher);

                        ZipOutputStream zip =
                                new ZipOutputStream(encrypted)
                ) {
                    addDirectoryToZip(source, source, zip);
                    zip.finish();
                }
            }

            replaceFile(temporary, output);

        } catch (Exception error) {
            deleteQuietly(temporary);
            throw error;
        }
    }

    /**
     * Restores a password-protected backup into a destination directory.
     * Existing destination data is preserved if restoration fails.
     */
    public static void restoreBackup(
            File backupFile,
            File destinationDirectory,
            char[] password
    ) throws Exception {

        validatePassword(password);

        if (backupFile == null || destinationDirectory == null) {
            throw new IOException("Backup file or restore destination is missing.");
        }

        File backup = backupFile.getCanonicalFile();
        File destination = destinationDirectory.getCanonicalFile();

        if (!backup.exists() || !backup.isFile()) {
            throw new IOException("Backup file does not exist.");
        }

        if (isInside(backup, destination)) {
            throw new IOException(
                    "Backup file cannot be located inside the restore destination."
            );
        }

        File parent = destination.getParentFile();

        if (parent == null) {
            throw new IOException("Invalid restore destination.");
        }

        if (!parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create restore parent directory.");
        }

        File staging = new File(
                parent,
                destination.getName() + ".restore-staging"
        );

        File previous = new File(
                parent,
                destination.getName() + ".restore-previous"
        );

        deleteRecursively(staging);
        deleteRecursively(previous);

        if (!staging.mkdirs()) {
            throw new IOException("Could not create restore staging directory.");
        }

        try {
            decryptBackup(backup, staging, password);
            replaceDirectory(staging, destination, previous);

        } catch (Exception error) {
            deleteRecursively(staging);
            throw error;
        } finally {
            deleteQuietly(previous);
        }
    }

    private static void decryptBackup(
            File backup,
            File staging,
            char[] password
    ) throws Exception {

        try (
                FileInputStream fileInput = new FileInputStream(backup);
                BufferedInputStream bufferedInput =
                        new BufferedInputStream(fileInput);
                DataInputStream header =
                        new DataInputStream(bufferedInput)
        ) {
            byte[] magic = new byte[MAGIC.length];
            header.readFully(magic);

            for (int i = 0; i < MAGIC.length; i++) {
                if (magic[i] != MAGIC[i]) {
                    throw new IOException("This is not a Trendit backup file.");
                }
            }

            int version = header.readInt();
            int iterations = header.readInt();

            if (version != VERSION) {
                throw new IOException("Unsupported backup version.");
            }

            if (iterations < 100000 || iterations > 1000000) {
                throw new IOException("Invalid backup encryption settings.");
            }

            byte[] salt = new byte[SALT_SIZE];
            byte[] iv = new byte[IV_SIZE];

            header.readFully(salt);
            header.readFully(iv);

            SecretKey key = deriveKey(password, salt, iterations);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    new GCMParameterSpec(TAG_SIZE, iv)
            );

            try (
                    CipherInputStream decrypted =
                            new CipherInputStream(header, cipher);

                    ZipInputStream zip =
                            new ZipInputStream(decrypted)
            ) {
                extractArchive(zip, staging);
            } catch (IOException error) {
                if (hasBadTagCause(error)) {
                    throw new IOException(
                            "Incorrect password or damaged backup file.",
                            error
                    );
                }
                throw error;
            }
        } catch (AEADBadTagException error) {
            throw new IOException(
                    "Incorrect password or damaged backup file.",
                    error
            );
        }
    }

    private static void extractArchive(
            ZipInputStream zip,
            File destination
    ) throws IOException {

        File canonicalRoot = destination.getCanonicalFile();
        String rootPath = canonicalRoot.getPath() + File.separator;

        Set<String> seenEntries = new HashSet<>();
        byte[] buffer = new byte[BUFFER_SIZE];

        long totalBytes = 0;
        int entryCount = 0;

        ZipEntry entry;

        while ((entry = zip.getNextEntry()) != null) {
            entryCount++;

            if (entryCount > MAX_ENTRIES) {
                throw new IOException("Backup contains too many files.");
            }

            String name = entry.getName();

            if (name == null || name.trim().isEmpty()
                    || name.startsWith("/")
                    || name.startsWith("\\")
                    || name.contains("\\")
                    || name.matches("^[A-Za-z]:.*")) {
                throw new IOException("Invalid backup entry path.");
            }

            String[] segments = name.split("/");

            for (String segment : segments) {
                if ("..".equals(segment) || ".".equals(segment)) {
                    throw new IOException("Unsafe backup entry path.");
                }
            }

            if (!seenEntries.add(name)) {
                throw new IOException("Backup contains duplicate entries.");
            }

            File output = new File(canonicalRoot, name)
                    .getCanonicalFile();

            String outputPath = output.getPath();

            if (!outputPath.equals(canonicalRoot.getPath())
                    && !outputPath.startsWith(rootPath)) {
                throw new IOException("Backup entry escapes restore directory.");
            }

            if (entry.isDirectory()) {
                if (!output.exists() && !output.mkdirs()) {
                    throw new IOException("Could not create restore directory.");
                }

                zip.closeEntry();
                continue;
            }

            File parent = output.getParentFile();

            if (parent == null || (!parent.exists() && !parent.mkdirs())) {
                throw new IOException("Could not create restore folder.");
            }

            long entryBytes = 0;

            try (FileOutputStream fileOutput =
                         new FileOutputStream(output)) {

                int read;

                while ((read = zip.read(buffer)) != -1) {
                    entryBytes += read;
                    totalBytes += read;

                    if (entryBytes > MAX_ENTRY_SIZE) {
                        throw new IOException("Backup file exceeds size limit.");
                    }

                    if (totalBytes > MAX_TOTAL_SIZE) {
                        throw new IOException("Backup exceeds total size limit.");
                    }

                    fileOutput.write(buffer, 0, read);
                }
            }

            zip.closeEntry();
        }
    }

    private static void addDirectoryToZip(
            File root,
            File current,
            ZipOutputStream zip
    ) throws IOException {

        File[] files = current.listFiles();

        if (files == null) {
            throw new IOException("Could not read backup source directory.");
        }

        for (File file : files) {
            if (file.isSymbolicLink()) {
                throw new IOException("Symbolic links are not supported in backups.");
            }

            String relative = root.toURI()
                    .relativize(file.toURI())
                    .getPath();

            if (relative.isEmpty()) {
                continue;
            }

            if (file.isDirectory()) {
                ZipEntry directoryEntry = new ZipEntry(
                        relative.endsWith("/") ? relative : relative + "/"
                );

                zip.putNextEntry(directoryEntry);
                zip.closeEntry();

                addDirectoryToZip(root, file, zip);

            } else if (file.isFile()) {
                ZipEntry fileEntry = new ZipEntry(relative);
                zip.putNextEntry(fileEntry);

                try (FileInputStream input = new FileInputStream(file)) {
                    byte[] buffer = new byte[BUFFER_SIZE];
                    int read;

                    while ((read = input.read(buffer)) != -1) {
                        zip.write(buffer, 0, read);
                    }
                }

                zip.closeEntry();
            }
        }
    }

    private static SecretKey deriveKey(
            char[] password,
            byte[] salt,
            int iterations
    ) throws GeneralSecurityException {

        PBEKeySpec spec = new PBEKeySpec(
                password,
                salt,
                iterations,
                KEY_SIZE
        );

        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(
                    "PBKDF2WithHmacSHA256"
            );

            byte[] encoded = factory.generateSecret(spec).getEncoded();

            try {
                return new SecretKeySpec(encoded, "AES");
            } finally {
                java.util.Arrays.fill(encoded, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }

    private static void validatePassword(char[] password)
            throws IOException {

        if (password == null || password.length < MIN_PASSWORD_LENGTH) {
            throw new IOException(
                    "Backup password must contain at least 10 characters."
            );
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] result = new byte[length];
        new SecureRandom().nextBytes(result);
        return result;
    }

    private static boolean isInside(File candidate, File directory)
            throws IOException {

        String candidatePath = candidate.getCanonicalPath();
        String directoryPath = directory.getCanonicalPath();

        return candidatePath.equals(directoryPath)
                || candidatePath.startsWith(
                        directoryPath + File.separator
                );
    }

    private static boolean hasBadTagCause(Throwable error) {
        Throwable current = error;

        while (current != null) {
            if (current instanceof AEADBadTagException) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }

    private static void replaceFile(File temporary, File destination)
            throws IOException {

        File parent = destination.getParentFile();

        File previous = new File(
                parent,
                destination.getName() + ".previous"
        );

        deleteQuietly(previous);

        boolean hadPrevious = destination.exists();

        if (hadPrevious && !destination.renameTo(previous)) {
            throw new IOException("Could not preserve the previous backup.");
        }

        if (!temporary.renameTo(destination)) {
            if (hadPrevious && !previous.renameTo(destination)) {
                Log.e(TAG, "Could not restore previous backup after replacement failure.");
            }

            throw new IOException("Could not finalize backup file.");
        }

        deleteQuietly(previous);
    }

    private static void replaceDirectory(
            File staging,
            File destination,
            File previous
    ) throws IOException {

        boolean hadPrevious = destination.exists();

        if (hadPrevious && !destination.renameTo(previous)) {
            throw new IOException("Could not preserve existing restore data.");
        }

        if (!staging.renameTo(destination)) {
            if (hadPrevious && !previous.renameTo(destination)) {
                Log.e(TAG, "Could not restore previous data after failed restore.");
            }

            throw new IOException("Could not finalize restored data.");
        }

        deleteRecursively(previous);
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "Could not delete temporary file: " + file.getName());
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }

        File[] children = file.listFiles();

        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }

        if (!file.delete()) {
            Log.w(TAG, "Could not delete: " + file.getAbsolutePath());
        }
    }
}
