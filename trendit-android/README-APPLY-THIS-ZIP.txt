TRENDIT ANDROID — ENCRYPTED STORAGE & DOWNLOADS UPDATE
=====================================================

This is a full-project source ZIP based on the Trendit Android project you
provided. It includes the existing app source plus the encrypted storage,
private attachment caching, portable backup/restore, and Downloads updates.

WHAT IS INCLUDED
----------------
- AES-256-GCM encrypted local DM snapshots using Android Keystore.
- Encrypted local caching of private DM attachment bytes.
- Automatic backups enabled by default every 24 hours, configurable to
  7, 30, or 90 days, or disabled; five newest backup files are retained.
- Password-protected portable backups using PBKDF2-HMAC-SHA256 and
  AES-256-GCM, with integrity verification and restore.
- Portable restore re-encrypts restored local data with the destination
  phone's Android Keystore key.
- Public post and Reel downloads saved in Android Downloads/Trendit.
- Existing Firebase DM delivery, push notifications, and calling source
  files are retained from the supplied project.

HOW TO APPLY
------------
1. Make a backup copy of your current project folder first.
2. Extract this ZIP. Open the extracted project folder
   `trendit-android-codex-personalized-for-you-feed`.
3. Copy its contents into the ROOT of your existing `trendit-android`
   repository, allowing the files to overwrite matching source files.
   Do not copy the outer ZIP folder as a nested folder inside the repo.
4. Keep your existing `.env` file and GitHub repository secrets. The ZIP
   does not replace your GitHub Actions secrets.
5. Commit the updated files to your current working branch and run the
   existing Android build workflow.

PORTABLE BACKUP NOTES
---------------------
- In Trendit Settings, choose Back Up Now and create a password of at least
  10 characters. Keep it safe; it cannot be recovered if lost.
- The resulting `.tbackup` file is stored under Trendit/Backups. Copy it to
  a safe location. To move to another phone, copy it into that phone's
  Trendit/Backups folder, then use Verify Backup before Restore Backup.
- Automatic backups are device-bound. Use the password-protected portable
  backup for reinstalling or moving to another phone.
- Only conversations and attachment files observed/cached by the app are
  included. This is not yet a guaranteed export of every never-opened
  historical conversation. Firebase remains the live messaging source;
  local encryption is not end-to-end encryption.
- WorkManager is best-effort. Android may delay automatic backups due to
  battery or storage conditions.

BUILD VERIFICATION
------------------
The source package was updated and structurally checked here, but a full
Gradle/Android build could not be run in this environment because the
Gradle distribution could not be downloaded (network DNS unavailable).
Run your GitHub Actions Android workflow before installing the APK.
