# SmartSchool Face Prototype 0.2.0 — enrollment, encrypted storage and recognition test

This standalone Android project is a **test prototype**, not a production attendance system. It adds the missing end-to-end functions that the earlier detection-only build did not contain.

## What this version is designed to do

1. Continuously read front-camera frames with CameraX.
2. Detect one face and check position, size, head pose and required landmarks.
3. Wait for a stable face, then automatically generate three facial embeddings for enrollment.
4. Average and L2-normalize the embeddings.
5. Encrypt the template file using an AES-GCM key held by Android Keystore.
6. Show saved IDs, display names, embedding dimensions and saved timestamps so local persistence can be inspected.
7. Reopen the app, decrypt the saved templates, and compare a new live embedding with them.
8. Show the closest identity and angular distance, or UNKNOWN FACE.
9. Allow deletion of all test templates.

**The app stores encrypted mathematical embeddings, not camera photos.** The encrypted file is private to this app installation and the encryption key is held in Android Keystore. Uninstalling the app or clearing its app data removes the local enrollment store.

## Model and preprocessing

- Detector: Google ML Kit face detection with landmarks and contours.
- Recognizer: Qualcomm AI Hub MobileFaceNet TFLite float model.
- Model contract expected by this app: `[1,112,112,3]` RGB float input and a 128-value output embedding.
- Alignment: five-point least-squares affine alignment to the 112x112 ArcFace reference geometry. The nose point uses the detected nose-bridge contour when available and falls back to ML Kit's nose-base landmark; this must be checked against the exact model export and real-device samples.
- Pixel input range: `[0,1]` RGB, following Qualcomm AI Hub model input conventions.
- Embeddings are checked for finite values and L2-normalized before storage/comparison.
- Similarity decision: angular distance. The app uses the MobileFaceNet demo's published default angle threshold of 74.18 degrees as a **starting point only**. It is not a validated threshold for this camera, alignment path, device or population.

Model references:
- Qualcomm MobileFaceNet model card: https://aihub.qualcomm.com/models/mobile_facenet
- Qualcomm model repository and model details: https://github.com/qualcomm/ai-hub-models/tree/main/src/qai_hub_models/models/mobile_facenet
- Original implementation/license reference: https://github.com/foamliu/MobileFaceNet (Apache-2.0)

The GitHub Actions workflow downloads the pinned Qualcomm v0.69.0 TFLite float archive at build time and places the `.tflite` file in `app/src/main/assets/`. The model binary is not committed to this source ZIP.

## Build without Android Studio

1. Create a new GitHub repository, for example `SmartSchoolFacePrototype`.
2. Extract this ZIP and upload the **contents** of the `SmartSchoolFacePrototype` folder to the repository root, including `.github/workflows/android-debug-apk.yml`.
3. Open **Actions** and run **Build SmartSchool Face Prototype APK**, or push a commit to `main`/`master`.
4. If the workflow succeeds, download artifact `SmartSchoolFacePrototype-0.2.0-Debug-APK` from that run.

The workflow downloads the model before running `gradle assembleDebug`. Android Studio is not required. The APK has not been compiled or tested on a physical device in the environment that produced this ZIP; GitHub Actions and device testing are still required.

## How to test the actual requirement

1. Install the APK and grant camera permission.
2. Enter a **test identity ID and test display name**.
3. Tap **Enroll test identity**. Keep one face centered and still. The app should report `Embedding generated 1/3`, `2/3`, `3/3`, then `ENROLLMENT SAVED`.
4. Confirm the identity appears under **Saved encrypted templates**, including its embedding dimension and saved time.
5. Close the app completely and reopen it. Confirm the same record is still listed. This verifies persistence and decryption after process restart.
6. Tap **Recognize saved identity** and look at the camera. The app should display a match candidate with the saved identity and angular distance, or `UNKNOWN FACE`.
7. Test a different consenting adult test participant and confirm it does not casually identify them as the enrolled person. This is only a smoke test, not a formal false-acceptance evaluation.
8. Use **Delete all test templates** to remove the stored test data.

## Known limitations — do not treat this as production-ready

- The five-point alignment uses ML Kit landmarks/contours and is not guaranteed to be identical to the alignment used to evaluate Qualcomm's published benchmark. In particular, ML Kit's nose landmark can differ from a model's expected nose-tip point.
- The 74.18-degree threshold is a published demo default, not calibrated for this app. False matches and missed matches must be measured with an appropriately consented validation set before any operational use.
- This prototype does not implement presentation-attack detection/liveness. A printed photo or screen replay may fool a basic face matcher.
- No attendance records are created. No cloud upload or student roster integration is included.
- A face match is not proof of a person's legal identity. Provide a manual attendance alternative and human review for uncertain cases.
- This is not an Android system biometric implementation and does not use device face-unlock templates or secure biometric hardware.

## Privacy and use restrictions

Use only with informed permission from test participants. For school use involving minors, obtain appropriate school authorization and parent/guardian consent, minimize collected data, define retention/deletion rules, restrict access, and provide a non-biometric alternative. Do not enroll real students with this experimental build.
