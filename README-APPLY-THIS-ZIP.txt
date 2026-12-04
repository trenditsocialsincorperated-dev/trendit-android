TRENDIT ANDROID — ENCRYPTED BACKUP REPLACEMENT FILES
====================================================

This package contains COMPLETE replacement files and new files for the
backup integration. It is not a diff and it is not a full copy of every
project file. Extract it at the ROOT of your existing trendit-android
repository and allow matching files to be overwritten.

REPLACEMENT / NEW FILES
-----------------------
- android/app/src/main/java/com/trendit/app/storage/BackupEngine.java
- android/app/src/main/java/com/trendit/app/storage/BackupWorker.java
- android/app/src/main/java/com/trendit/app/storage/TrenditStoragePaths.java
- android/app/src/main/java/com/trendit/app/storage/DriveBackupClient.java
- android/app/src/main/java/com/trendit/app/storage/DriveAuthorizationActivity.java
- android/app/src/main/java/com/trendit/app/storage/TrenditStoragePlugin.java
- android/app/src/main/java/com/trendit/app/MainActivity.java
- android/app/src/main/AndroidManifest.xml
- android/app/build.gradle
- src/services/trenditStorageService.ts
- src/pages/SettingsPage.tsx
- TRENDIT-ENCRYPTED-LOCAL-STORAGE.md

WHAT THIS UPDATE DOES
---------------------
- Keeps password-protected TRNDBKUP v1 backup compatibility.
- Adds device-bound AES-256-GCM automatic .tbackup files using Android
  Keystore, scheduled by WorkManager every 1, 7, 30, or 90 days.
- Keeps the five newest automatic backup files.
- Stores encrypted per-thread DM snapshots in the Trendit storage folder.
- Adds Google Drive appDataFolder authorization and encrypted backup
  upload/list/download/restore/delete operations.
- Fixes the SettingsPage native-storage availability check and aligns
  its status fields with the native Capacitor plugin.
- Updates the GitHub Actions workflow to install Android API 36.

IMPORTANT LIMITATIONS
---------------------
- Firebase Firestore remains the live source of truth. Only message snapshots
  observed while a thread is open are archived locally.
- Attachments, voice notes, downloaded posts, profiles, and other remote
  Firestore data are not yet included in the encrypted backup source.
- Automatic .tbackup files are device-bound and cannot be decrypted on
  another phone or after loss of the Android Keystore key.
- Manual .trnd files are password-protected containers, but encrypted chat
  snapshots inside them still use the original device's Keystore key.
- Google Drive files are uploaded as already-encrypted containers into the
  hidden appDataFolder. Drive authorization is separate from Trendit's
  normal sign-in. Access tokens are short-lived and held in memory; authorize
  again after token expiry or an app restart.
- This is not end-to-end encryption for Firebase messages.

APPLY
-----
1. Make a backup copy of your current repository.
2. Extract this ZIP directly into the repository ROOT.
3. Allow the complete replacement files to overwrite the matching files.
4. Keep your existing .env file, GitHub secrets, Firebase configuration,
   signing keys, push notification code, and calling code.
5. Commit the changed files and run the Android build workflow.
6. Update .github/workflows/build-android.yml separately through GitHub's
   website if you want the API 36 workflow change. The workflow file is
   intentionally excluded from this ZIP to avoid GitHub App workflow scope.
7. Test automatic scheduling, Back Up Now, chat snapshot creation,
   password backup/restore, and Google Drive authorization/upload/restore.

BUILD STATUS
------------
The TypeScript files passed a syntax transpilation check and the Android
manifest passed XML parsing. A full Gradle build could not be run here:
the Gradle wrapper could not download Gradle 8.14.3 because network DNS was
unavailable. The GitHub Actions build remains required before installing
the APK.
