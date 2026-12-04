
package com.trendit.app.storage;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Trendit encrypted backup engine.
 *
 * Backup format:
 * MAGIC | VERSION | ITERATIONS | SALT | IV | AES-GCM CIPHERTEXT
 *
 * The encrypted payload is a ZIP archive of the supplied backup directory.
 */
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
    private static final int HEADER_SIZE =
            MAGIC.length + 4 + 4 + SALT_SIZE + IV_SIZE;

    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MIN_PASSWORD_LENGTH = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    private BackupEngine() {
    }

    /**
     * Creates an encrypted backup of a directory.
     *
     * @param sourceDirectory Directory containing Trendit backup data.
     * @param destination Encrypted backup output file.
     * @param password User-supplied backup password.
     */
    public static void createBackup(
            File sourceDirectory,
            File destination,
            char[] password
    ) throws IOException, GeneralSecurityException {

        validatePassword(password);

        if (sourceDirectory == null ||
                !sourceDirectory.isDirectory()) {
            throw new IOException("Backup source directory does not exist.");
        }

        if (destination == null) {
            throw new IOException("Backup destination is invalid.");
        }

        File source = sourceDirectory.getCanonicalFile();
        File output = destination.getCanonicalFile();

        if (output.toPath().startsWith(source.toPath())) {
            throw new IOException(
                    "Backup destination cannot be inside its source directory."
            );
        }

        File parent = output.getParentFile();

        if (parent == null || (!parent.exists() && !parent.mkdirs())) {
            throw new IOException("Unable to create backup directory.");
        }

        File temporary = new File(
                parent,
                output.getName() + ".tmp"
        );

        byte[] salt = new byte[SALT_SIZE];
        byte[] iv = new byte[IV_SIZE];

        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(iv);

        byte[] header = buildHeader(salt, iv);

        try {
            SecretKey key = deriveKey(password, salt, ITERATIONS);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    key,
                    new GCMParameterSpec(TAG_SIZE, iv)
            );

            cipher.updateAAD(header);

            try (
                    OutputStream fileOutput = new BufferedOutputStream(
                            new FileOutputStream(temporary)
                    )
            ) {
                fileOutput.write(header);

                try (
                        CipherOutputStream encryptedOutput =
                                new CipherOutputStream(fileOutput, cipher);

                        ZipOutputStream zipOutput =
                                new ZipOutputStream(encryptedOutput)
                ) {
                    addDirectoryToZip(
                            source,
                            source,
                            zipOutput
                    );
                }
            }

            replaceFile(temporary, output);

            Log.i(TAG, "Encrypted backup created successfully.");

        } catch (IOException | GeneralSecurityException e) {
            deleteQuietly(temporary);
            throw e;

        } finally {
            Arrays.fill(salt, (byte) 0);
            Arrays.fill(iv, (byte) 0);
        }
    }

    /**
     * Restores an encrypted backup into a directory.
     *
     * Existing destination data is preserved until the new backup
     * has been fully decrypted and validated.
     */
    public static void restoreBackup(
            File backupFile,
            File destinationDirectory,
            char[] password
    ) throws IOException, GeneralSecurityException {

        validatePassword(password);

        if (backupFile == null || !backupFile.isFile()) {
            throw new IOException("Backup file does not exist.");
        }

        if (destinationDirectory == null) {
            throw new IOException("Restore destination is invalid.");
        }

        File backup = backupFile.getCanonicalFile();
        File destination = destinationDirectory.getCanonicalFile();

        if (destination.toPath().startsWith(backup.toPath())) {
            throw new IOException("Invalid restore destination.");
        }

        File parent = destination.getParentFile();

        if (parent == null ||
                (!parent.exists() && !parent.mkdirs())) {
            throw new IOException("Unable to create restore directory.");
        }

        File staging = new File(
                parent,
                destination.getName() + ".trendit-staging"
        );

        File rollback = new File(
                parent,
                destination.getName() + ".trendit-rollback"
        );

        File decryptedArchive = new File(
                parent,
                destination.getName() + ".trendit-restore.tmp"
        );

        deleteRecursively(staging);
        deleteRecursively(rollback);
        deleteQuietly(decryptedArchive);

        try {
            decryptBackup(
                    backup,
                    decryptedArchive,
                    password
            );

            if (!staging.mkdirs()) {
                throw new IOException("Unable to create restore staging directory.");
            }

            extractArchive(decryptedArchive, staging);

            // Only replace the current destination after extraction
            // and authenticated decryption have completed successfully.

            boolean hadOriginal = destination.exists();

            if (hadOriginal && !destination.renameTo(rollback)) {
                throw new IOException(
                        "Unable to preserve existing Trendit data."
                );
            }

            if (!staging.renameTo(destination)) {

                if (hadOriginal) {
                    boolean restored = rollback.renameTo(destination);

                    if (!restored) {
                        throw new IOException(
                                "Restore failed and rollback could not complete. "
                                        + "Original data remains in: "
                                        + rollback.getAbsolutePath()
                        );
                    }
                }

                throw new IOException("Unable to install restored backup.");
            }

            if (hadOriginal) {
                deleteRecursively(rollback);
            }

            Log.i(TAG, "Backup restored successfully.");

        } catch (IOException | GeneralSecurityException e) {

            if (destination.exists() && rollback.exists()) {
                // Do not overwrite a destination that may already
                // contain the restored data.
                Log.e(TAG, "Rollback directory retained for safety.");
            }

            throw e;

        } finally {
            deleteRecursively(staging);
            deleteQuietly(decryptedArchive);
        }
    }

    /**
     * Decrypts into a temporary archive.
     * Reading to EOF forces AES-GCM authentication to complete
     * before any restored data is installed.
     */
    private static void decryptBackup(
            File backup,
            File output,
            char[] password
    ) throws IOException, GeneralSecurityException {

        byte[] header = new byte[HEADER_SIZE];
        byte[] salt = new byte[SALT_SIZE];
        byte[] iv = new byte[IV_SIZE];

        try (
                InputStream input = new BufferedInputStream(
                        new FileInputStream(backup)
                )
        ) {

            readFully(input, header);

            for (int i = 0; i < MAGIC.length; i++) {
                if (header[i] != MAGIC[i]) {
                    throw new IOException("Invalid Trendit backup file.");
                }
            }

            int version = readInt(header, MAGIC.length);
            int iterations = readInt(header, MAGIC.length + 4);

            if (version != VERSION) {
                throw new IOException("Unsupported backup version.");
            }

            if (iterations < 100000 || iterations > 1000000) {
                throw new IOException("Invalid encryption parameters.");
            }

            System.arraycopy(
                    header,
                    MAGIC.length + 8,
                    salt,
                    0,
                    SALT_SIZE
            );

            System.arraycopy(
                    header,
                    MAGIC.length + 8 + SALT_SIZE,
                    iv,
                    0,
                    IV_SIZE
            );

            SecretKey key = deriveKey(password, salt, iterations);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    new GCMParameterSpec(TAG_SIZE, iv)
            );

            cipher.updateAAD(header);

            try (
                    CipherInputStream decrypted =
                            new CipherInputStream(input, cipher);

                    OutputStream archive = new BufferedOutputStream(
                            new FileOutputStream(output)
                    )
            ) {

                byte[] buffer = new byte[BUFFER_SIZE];
                int count;

                while ((count = decrypted.read(buffer)) != -1) {
                    archive.write(buffer, 0, count);
                }

                Arrays.fill(buffer, (byte) 0);
            }

        } catch (IOException e) {
            deleteQuietly(output);

            Throwable cause = e.getCause();

            if (cause instanceof AEADBadTagException) {
                throw new GeneralSecurityException(
                        "Incorrect password or backup integrity check failed.",
                        cause
                );
            }

            throw e;

        } finally {
            Arrays.fill(header, (byte) 0);
            Arrays.fill(salt, (byte) 0);
            Arrays.fill(iv, (byte) 0);
        }
    }

    private static void extractArchive(
            File archive,
            File staging
    ) throws IOException {

        String canonicalRoot =
                staging.getCanonicalPath() + File.separator;

        try (
                ZipInputStream zip = new ZipInputStream(
                        new BufferedInputStream(
                                new FileInputStream(archive)
                        )
                )
        ) {

            ZipEntry entry;

            while ((entry = zip.getNextEntry()) != null) {

                File target = new File(staging, entry.getName());

                String canonicalTarget = target.getCanonicalPath();

                if (!canonicalTarget.startsWith(canonicalRoot)) {
                    throw new IOException(
                            "Unsafe path detected in backup archive."
                    );
                }

                if (entry.isDirectory()) {

                    if (!target.exists() && !target.mkdirs()) {
                        throw new IOException(
                                "Unable to create restored directory."
                        );
                    }

                } else {

                    File targetParent = target.getParentFile();

                    if (targetParent == null ||
                            (!targetParent.exists() &&
                                    !targetParent.mkdirs())) {
                        throw new IOException(
                                "Unable to create restored file directory."
                        );
                    }

                    try (
                            OutputStream output = new BufferedOutputStream(
                                    new FileOutputStream(target)
                            )
                    ) {

                        byte[] buffer = new byte[BUFFER_SIZE];
                        int count;

                        while ((count = zip.read(buffer)) != -1) {
                            output.write(buffer, 0, count);
                        }

                        Arrays.fill(buffer, (byte) 0);
                    }
                }

                zip.closeEntry();
            }
        }
    }

    private static void addDirectoryToZip(
            File root,
            File current,
            ZipOutputStream zip
    ) throws IOException {

        File[] files = current.listFiles();

        if (files == null) {
            throw new IOException(
                    "Unable to read backup source directory: "
                            + current.getAbsolutePath()
            );
        }

        Arrays.sort(files, (a, b) ->
                a.getName().compareTo(b.getName())
        );

        for (File file : files) {

            if (file.isSymbolicLink()) {
                throw new IOException(
                        "Symbolic links are not supported in backups."
                );
            }

            String relative = root.toPath()
                    .relativize(file.toPath())
                    .toString()
                    .replace(File.separatorChar, '/');

            if (file.isDirectory()) {

                ZipEntry directoryEntry =
                        new ZipEntry(relative + "/");

                zip.putNextEntry(directoryEntry);
                zip.closeEntry();

                addDirectoryToZip(root, file, zip);

            } else if (file.isFile()) {

                zip.putNextEntry(new ZipEntry(relative));

                try (InputStream input = new BufferedInputStream(
                        new FileInputStream(file)
                )) {

                    byte[] buffer = new byte[BUFFER_SIZE];
                    int count;

                    while ((count = input.read(buffer)) != -1) {
                        zip.write(buffer, 0, count);
                    }

                    Arrays.fill(buffer, (byte) 0);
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
            SecretKeyFactory factory =
                    SecretKeyFactory.getInstance(
                            "PBKDF2WithHmacSHA256"
                    );

            byte[] key = factory.generateSecret(spec).getEncoded();

            try {
                return new SecretKeySpec(key, "AES");
            } finally {
                Arrays.fill(key, (byte) 0);
            }

        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] buildHeader(
            byte[] salt,
            byte[] iv
    ) {

        byte[] header = new byte[HEADER_SIZE];

        System.arraycopy(
                MAGIC, 0, header, 0, MAGIC.length
        );

        writeInt(header, MAGIC.length, VERSION);
        writeInt(header, MAGIC.length + 4, ITERATIONS);

        System.arraycopy(
                salt, 0, header, MAGIC.length + 8, SALT_SIZE
        );

        System.arraycopy(
                iv,
                0,
                header,
                MAGIC.length + 8 + SALT_SIZE,
                IV_SIZE
        );

        return header;
    }

    private static void validatePassword(
            char[] password
    ) {

        if (password == null ||
                password.length < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Backup password must contain at least 10 characters."
            );
        }
    }

    private static void readFully(
            InputStream input,
            byte[] buffer
    ) throws IOException {

        int offset = 0;

        while (offset < buffer.length) {
            int count = input.read(
                    buffer,
                    offset,
                    buffer.length - offset
            );

            if (count == -1) {
                throw new IOException("Backup file is incomplete.");
            }

            offset += count;
        }
    }

    private static int readInt(
            byte[] bytes,
            int offset
    ) {

        return ((bytes[offset] & 0xff) << 24)
                | ((bytes[offset + 1] & 0xff) << 16)
                | ((bytes[offset + 2] & 0xff) << 8)
                | (bytes[offset + 3] & 0xff);
    }

    private static void writeInt(
            byte[] bytes,
            int offset,
            int value
    ) {

        bytes[offset] = (byte) (value >>> 24);
        bytes[offset + 1] = (byte) (value >>> 16);
        bytes[offset + 2] = (byte) (value >>> 8);
        bytes[offset + 3] = (byte) value;
    }

    private static void replaceFile(
            File temporary,
            File destination
    ) throws IOException {

        if (destination.exists() && !destination.delete()) {
            throw new IOException(
                    "Unable to replace existing backup."
            );
        }

        if (!temporary.renameTo(destination)) {
            throw new IOException(
                    "Unable to finalize encrypted backup."
            );
        }
    }

    private static void deleteQuietly(File file) {

        if (file != null && file.exists()) {
            file.delete();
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

        file.delete();
    }
}
