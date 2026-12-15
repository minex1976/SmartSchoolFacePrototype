# SmartSchool Face Prototype 0.1.0

A standalone Android prototype for continuous front-camera face detection and live quality diagnostics. It is deliberately separate from the existing SmartSchoolAttendance project.

## What this prototype does

- Opens the front camera using CameraX.
- Continuously analyzes frames with `ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST`.
- Uses ML Kit Face Detection in accurate mode with facial landmarks and tracking enabled.
- Shows a live face bounding box and diagnostics for face count, size, position, head pose, tracking ID, and landmark availability.
- Does not require a capture button.
- Does not save camera images, face embeddings, or biometric templates.

## What it does not do yet

This is the first camera/detection milestone, not a complete identity-recognition product. It does not enroll people, generate embeddings, compare identities, or record attendance. It also does not yet implement a validated five-point affine alignment or a recognition model. Those stages must be added only after selecting and testing a compatible model and preprocessing contract. The green status means the current basic geometric/landmark checks passed; it is not proof of identity or recognition quality.

## Build

1. Open this folder in Android Studio (Giraffe or newer; Android Gradle Plugin 8.7.3).
2. Use JDK 17 and install Android SDK 35.
3. Allow Gradle to sync and download dependencies.
4. Connect an Android phone, grant camera permission, and run the `app` configuration.

The project has not been built or tested on a physical device in this environment. Verify compilation and camera behavior on the target phone before using it beyond prototype testing.

## Privacy

Use only with informed permission from test participants. This prototype processes frames on-device and does not persist images or biometric templates. Do not use it for attendance decisions; it does not identify anyone.


## Build with GitHub Actions (no Android Studio required)

1. Create a new GitHub repository.
2. Upload **the contents of this project folder** to the repository root. The
   `.github/workflows/android-debug-apk.yml` file must be included.
3. Open the repository's **Actions** tab.
4. Select **Build SmartSchool Face Prototype APK** and run it with
   **Run workflow**, or push a commit to `main`/`master`.
5. When the workflow finishes successfully, open the run and download the
   `SmartSchoolFacePrototype-Debug-APK` artifact.

The workflow installs Gradle 8.9 and uses the GitHub-hosted Android SDK/JDK
environment. Android Studio is not needed. The artifact is a debug APK for
device testing; it is not a Play Store release.

If GitHub reports a build error, share the failed Actions log so the exact
problem can be corrected.
