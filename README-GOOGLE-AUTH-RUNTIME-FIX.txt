TRENDIT ANDROID GOOGLE AUTH RUNTIME FIX

This ZIP contains the previous encrypted-storage compile-fix files plus a corrected complete replacement for android/app/build.gradle.

Fix: play-services-auth is pinned to 21.6.0 instead of 22.0.0. Google Play services 22.0.0 removed the legacy Google Sign-In APIs, including com.google.android.gms.auth.api.signin.GoogleSignIn, which the installed Capacitor Firebase Authentication plugin still references during startup.

Apply by extracting this ZIP over the project, preserving the existing project files. The GitHub Actions workflow is intentionally not included. Then run the Android build workflow again and install the new APK.

This package has been ZIP-integrity checked and the Gradle dependency line verified. A Gradle build was not run in this environment.
