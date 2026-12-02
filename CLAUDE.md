# TV Hub

Android TV / Fire TV / phone app (Kotlin, Jetpack Compose). The Android project is in `tvapp/`.

- Build: GitHub Actions (`.github/workflows/build.yml`) runs `gradle assembleDebug` in `tvapp/` on every
  push to main and uploads `tvhub-debug-apk`. Check failed runs with `gh run list` / `gh run view --log-failed`.
- `tvapp/.github/` is not used by GitHub; the root workflow is the real one.
- Bump `versionCode` / `versionName` in `tvapp/app/build.gradle.kts` with each release.
- The debug keystore is committed on purpose so every APK installs over the previous one.
- NEVER commit `tvapp/app/src/main/assets/trakt_client_secret.txt` (Trakt Client Secret). It is in
  `.gitignore`. The Client ID file (`trakt_client_id.txt`) is fine to commit.
