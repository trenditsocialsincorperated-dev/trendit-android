package com.trendit.app.storage;

import android.content.Context;
import android.util.Log;

import java.io.File;

public final class TrenditStoragePaths {
    private static final String TAG = "TrenditStoragePaths";
    private static final String ROOT_NAME = "Trendit";

    private TrenditStoragePaths() {}

    public static File root(Context context) {
        File[] mediaDirs = context.getExternalMediaDirs();
        if (mediaDirs != null) {
            for (File mediaDir : mediaDirs) {
                if (mediaDir == null) continue;
                File candidate = new File(mediaDir, ROOT_NAME);
                if ((candidate.isDirectory() || candidate.mkdirs())
                        && candidate.canWrite()) {
                    return candidate;
                }
            }
        }

        File fallback = new File(context.getFilesDir(), ROOT_NAME);
        if (!fallback.isDirectory() && !fallback.mkdirs()) {
            Log.e(TAG, "Could not create internal Trendit storage folder.");
        }
        return fallback;
    }

    public static File data(Context context) {
        return new File(root(context), "Data");
    }

    public static File backups(Context context) {
        return new File(root(context), "Backups");
    }

    public static File databases(Context context) {
        return new File(data(context), "Databases");
    }

    public static File privateAttachments(Context context) {
        return new File(data(context), "Media/Private Attachments");
    }

    public static File voiceNotes(Context context) {
        return new File(data(context), "Media/Voice Notes");
    }

    public static File profiles(Context context) {
        return new File(data(context), "Profile");
    }

    public static void initialize(Context context) throws Exception {
        ensureDirectory(root(context));
        ensureDirectory(data(context));
        ensureDirectory(backups(context));
        ensureDirectory(databases(context));
        ensureDirectory(privateAttachments(context));
        ensureDirectory(voiceNotes(context));
        ensureDirectory(profiles(context));
    }

    private static void ensureDirectory(File directory) throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new Exception("Could not create Trendit folder: " + directory);
        }
    }
}
