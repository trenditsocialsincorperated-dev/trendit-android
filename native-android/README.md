# Trendit Native Android (Kotlin)

This is the new native Android application track. It is intentionally isolated from the existing Capacitor app in `android/`; website and current Android production work remain untouched.

## Stack
- Kotlin + Jetpack Compose / Material 3
- Single-activity app with Firebase Authentication state
- Existing Firebase project: `trend-it-c7ea4`
- Firebase Auth and Firestore SDKs
- Android API 24 minimum, API 36 compile/target

## Open and build
Open the `native-android` folder in Android Studio (Jellyfish or newer) and allow Gradle sync. Use JDK 21.

Build debug APK from the Android Studio Gradle tool window with `app > Tasks > build > assembleDebug`, or run `gradle :app:assembleDebug` from this directory when Gradle is installed.

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Current milestone
- Native Compose app shell and navigation
- Firebase Auth session listener
- Email/password sign-in
- Dedicated native application ID matching the existing Trendit Android Firebase registration

## Important
The current Capacitor app and its notification/call implementation are not modified. This is a foundation, not a feature-complete replacement yet. We will port and validate messaging, FCM quick replies, Agora calling, Drive backup and the rest feature by feature before switching users to this app.
