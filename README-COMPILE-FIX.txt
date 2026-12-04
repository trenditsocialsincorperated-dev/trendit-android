TRENDIT ANDROID BACKUP UPDATE — JAVA COMPILE FIX

This ZIP is the same 13-file backup update previously supplied, with one targeted correction in:
android/app/src/main/java/com/trendit/app/storage/TrenditStoragePlugin.java

The runAsync helper now accepts a ThrowingRunnable whose run() method declares throws Exception. This lets checked exceptions from backup creation/restoration, storage path initialization, and encrypted chat archive operations reach the existing catch block, where the Capacitor call is rejected safely.

No notification, push, Google sign-in, or calling implementation was changed. The GitHub Actions workflow is intentionally not included. Extract/commit this ZIP over the existing project, then rerun the Android build workflow.

Build verification: Gradle compilation could not be run in this environment because the Gradle distribution download was blocked by unavailable network access. The reported checked-exception mismatch has been corrected at its source; the next GitHub Actions run is the definitive build check.
