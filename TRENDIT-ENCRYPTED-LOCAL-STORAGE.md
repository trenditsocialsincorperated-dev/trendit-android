# Trendit encrypted local storage — first milestone

## Android folder

The native Android storage plugin initialises this folder on Android 10 and later:

`Android/media/com.trendit.app/Trendit/`

On Android 9 and earlier, it uses the app-specific external files directory because the modern `Android/media` app namespace is not consistently available on those releases.

- `Databases/` — one encrypted snapshot file per DM thread (`.tdb.enc`).
- `Backups/` — encrypted backup containers (`.tbackup`).
- `Media/Private Attachments/` — reserved for the next attachment-encryption milestone.
- `Media/Voice Notes/` — reserved for the next attachment-encryption milestone.
- `Profile/` — reserved for private profile cache work.

The directory is created automatically when the Android app starts.

## Cryptography

- Thread snapshots are encrypted using AES-256-GCM.
- Backup containers are also encrypted using AES-256-GCM.
- The AES key is generated and retained by Android Keystore under the alias `trendit_local_archive_key`.
- A fresh GCM IV is generated for every encryption operation. The encrypted file begins with the `TRN1` format marker, followed by the IV and authenticated ciphertext.
- Thread filenames are SHA-256 hashes of their thread IDs; readable participant IDs are not used in filenames.

## Automatic backups

Android WorkManager schedules unique periodic work at 1, 7, 30, or 90 day intervals. Automatic backups are enabled by default at one day. Disabling the setting cancels periodic work but does not delete existing backups. The app retains the five newest `.tbackup` files. Users can create a backup immediately from Settings.

WorkManager is best-effort: Android battery, storage, and background-execution policies can delay a scheduled run.

## Important limitations of this milestone

1. The app's existing Firebase Firestore DM implementation remains the live source of truth. This change creates encrypted local snapshots; it does not encrypt Firestore message fields or make the current messaging system end-to-end encrypted.
2. The current snapshot captures message records observed by the Android app while a thread is open. A complete account-wide local archive needs a sync/import strategy for every thread, including messages not opened on that device.
3. The Keystore key is device-bound and is not exported. Backups cannot yet be restored on another phone, and app removal/key loss can make the external encrypted files unreadable. A user-controlled recovery key and verified restore flow are required before advertising cross-device backup.
4. Media directories are created but attachments are not yet copied into encrypted local storage. That is a separate implementation milestone.
5. The current archive format is encrypted JSON snapshots, not SQLCipher. A SQLCipher-backed local database and transactional migration should be considered before treating this as the final database architecture.

Do not describe this milestone as full end-to-end encryption or WhatsApp-equivalent backup parity.
