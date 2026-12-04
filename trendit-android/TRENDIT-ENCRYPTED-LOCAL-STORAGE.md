# Trendit encrypted local storage — Android implementation

## Folder structure

The Android storage plugin initialises `Android/media/com.trendit.app/Trendit/` on Android 10 and later. Older Android releases use the app-specific external files directory.

- `Databases/` — encrypted JSON snapshots for DM threads observed by the app (`.tdb.enc`).
- `Backups/` — encrypted automatic device backups and password-protected portable backups (`.tbackup`).
- `Media/Private Attachments/` — encrypted local copies of private-chat attachments observed by the app (`.tdm.enc`).
- `Media/Images`, `Media/Videos`, `Media/Documents`, `Media/Voice Notes`, and `Media/Stickers` — reserved category folders for future encrypted media workflows.
- `Profile/` — reserved private profile cache folders.

## Local encryption

- Local thread snapshots and cached private attachments use AES-256-GCM with a fresh IV per file.
- The local key is generated and retained by Android Keystore under `trendit_local_archive_key`; it is not exported.
- Local encrypted files use the `TRN1` marker, followed by the IV and authenticated ciphertext.
- Thread and attachment filenames are opaque SHA-256-derived identifiers rather than readable participant names.
- Attachment downloads are performed off the UI thread and streamed through encryption before the encrypted file is committed.

## Automatic backups

WorkManager schedules unique periodic work at 1, 7, 30, or 90 day intervals. Automatic backups are enabled by default every 24 hours. Disabling the setting cancels periodic work without deleting existing files. The app retains the five newest `.tbackup` files. Automatic backups contain already-encrypted message snapshots and private attachment archives and are encrypted again with the device's Keystore key.

WorkManager is best-effort: Android battery, storage, and background-execution policies can delay a scheduled run. A 24-hour interval is not an exact alarm.

## Portable backup and restore

The manual **Back Up Now** flow creates a portable backup protected by a user-supplied password. A 16-byte random salt and 12-byte random IV are used with PBKDF2-HMAC-SHA256 (250,000 iterations) and AES-256-GCM. The portable archive includes message snapshots and encrypted private-chat attachments after they are decrypted inside the app's private cache and placed inside the outer authenticated encrypted container.

On restore, the portable container is authenticated and extracted to a staging directory first. Each restored payload is then encrypted again using the destination phone's Android Keystore key before it is committed to Trendit's local storage. This is what makes the portable backup usable after reinstalling or switching Android devices. The user must copy the `.tbackup` file into the new installation's `Trendit/Backups` folder before running Verify or Restore; the same password is required. Losing the password makes the portable backup unrecoverable.

Restore currently merges/replaces matching local archive files after staging and validation; it does not delete unrelated existing local archives.

## Important scope and limitations

1. Firebase Firestore remains the live source of truth. Local encryption does not encrypt Firestore message fields or make messaging end-to-end encrypted.
2. Local snapshots and attachment caching are triggered by thread messages observed by the app. This is not yet a guaranteed account-wide background export of every historical conversation that has never been opened on the device.
3. Portable backups include the local snapshots and private attachment files that exist when the backup is created. They do not independently fetch missing cloud history or media.
4. Public post/reel downloads are saved through Android MediaStore directly under the standard `Downloads` folder, separate from the private Trendit storage tree.
5. This is encrypted file-based local storage, not SQLCipher.
