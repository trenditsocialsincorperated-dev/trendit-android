# Trendit encrypted local storage — Android milestone

## Storage layout

On Android, Trendit creates this folder automatically:

`Android/media/com.trendit.app/Trendit/`

If Android does not provide a writable external media directory, Trendit falls back to its private app files directory.

```text
Trendit/
├── Data/
│   ├── Databases/                 # Encrypted private-chat snapshots
│   ├── Media/
│   │   ├── Private Attachments/   # Reserved; not populated yet
│   │   └── Voice Notes/           # Reserved; not populated yet
│   └── Profile/                   # Reserved; not populated yet
└── Backups/
    ├── *.tbackup                  # Automatic, device-bound backups
    └── *.trnd                     # Portable password-protected backups
```

This storage update does not implement post/Reel download handling. The backup folder is reserved for Trendit backup data, not downloaded posts or media.

## Encryption formats

- Private-chat snapshots use AES-256-GCM. The key is generated and retained by Android Keystore under `trendit_local_archive_key`. Each thread filename is a SHA-256 hash of its thread ID. Snapshot files use the `TRN1` marker, followed by a 12-byte IV and authenticated ciphertext.
- Automatic `.tbackup` files use AES-256-GCM with a separate Android Keystore key, `trendit_auto_backup_key_v1`. Each file contains the `TRNDAUTO1` marker, format version, IV, and encrypted ZIP data. The five newest automatic backups are retained.
- Manual `.trnd` backups retain the portable `TRNDBKUP` version-1 format: marker, version, PBKDF2 iteration count, salt, IV, and AES-GCM-encrypted ZIP data. The password must contain at least 10 characters.
- Google Drive uploads use the Drive `appDataFolder` area. Files uploaded there are already encrypted backup containers; Drive does not receive plaintext archive contents.

## Automatic scheduling

WorkManager schedules unique periodic work at 1, 7, 30, or 90 day intervals. Automatic backups are enabled by default at one day. Disabling the setting cancels periodic work but keeps existing backups. The Settings page's **Back Up Now** action creates an immediate Keystore-encrypted `.tbackup`.

WorkManager is best-effort. Android battery, storage, and background-execution policies can delay scheduled work.

## Scope and limitations

1. Firebase Firestore remains the live source of truth. The local archive does not encrypt Firestore message fields and does not make messaging end-to-end encrypted.
2. The Android app archives message snapshots observed while a thread is open. It does not yet sync every account thread or recover messages never loaded on that device.
3. Automatic `.tbackup` files are device-bound and cannot be decrypted on a different phone. App removal or loss of the Android Keystore key can make them unrecoverable.
4. Manual `.trnd` containers are password-protected and can be restored on another device, but chat snapshot files inside them are still encrypted with the original device's Keystore key. Portable chat-archive recovery needs a separate user-controlled recovery-key design.
5. The media and profile folders are created but attachments, voice notes, downloaded posts, profile caches, and the rest of the app's Firestore data are not yet copied into encrypted local storage.
6. The chat archive currently stores encrypted JSON snapshots, not a SQLCipher database. It is not a replacement for the live Firestore message store.
7. Google Drive authorization is a separate user-consent flow from Trendit's normal sign-in. Drive access tokens are held in memory for the current app process; after the access token expires or the app restarts, the user may need to authorize again. Disconnecting clears Trendit's local token state; it does not revoke Google's consent.

Do not describe this milestone as full end-to-end encryption, full account-wide backup, or WhatsApp-equivalent backup parity.
