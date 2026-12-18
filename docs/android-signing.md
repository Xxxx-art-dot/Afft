# Android Release Signing (Off-Repo)

Release signing is optional and driven strictly by environment variables in
`android/app/build.gradle.kts` (no keystore or secrets are stored in this repo).
When those variables are absent, `assembleDebug` and Android CI stay green and
skip release signing.

## 1. Generate the keystore off-repo

Run on a trusted dev machine (not inside the repo and not on the 4 GiB VPS).
Back up the `.jks` file and password in a password manager; losing the key means
future release APKs cannot update an existing install without uninstalling first.

```bash
mkdir -p "$HOME/.local/share/akram-hub-keys"
chmod 700 "$HOME/.local/share/akram-hub-keys"
keytool -genkeypair -v \
  -keystore "$HOME/.local/share/akram-hub-keys/akram-hub-release.jks" \
  -storetype PKCS12 \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -alias akram-hub
```

`keytool` prompts for the password interactively so it does not enter shell
history. In PKCS12 keystores on JDK 17, the key password matches the keystore
password—use that same value for both password variables below.

## 2. Configure GitHub Actions Secrets (CI release APK)

Encode the keystore to base64:

```bash
# Linux
base64 -w 0 "$HOME/.local/share/akram-hub-keys/akram-hub-release.jks"
# macOS (Android CI strips whitespace/newlines automatically)
base64 -i "$HOME/.local/share/akram-hub-keys/akram-hub-release.jks"
```

Add four **Repository secrets** under
**Settings → Secrets and variables → Actions → New repository secret**:

| Secret name | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Base64 output from the command above |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password chosen in `keytool` |
| `ANDROID_KEY_ALIAS` | Key alias (e.g. `akram-hub`) |
| `ANDROID_KEY_PASSWORD` | Key password (same as keystore password for PKCS12) |

Once all four secrets are set, `.github/workflows/android-ci.yml` decodes the
keystore into `$RUNNER_TEMP`, runs `assembleRelease`, deletes the temporary file,
and uploads the `akram-hub-release-apk` artifact (`app-release.apk`) on pushes
to `main` touching Android paths or on manual **Actions → Android CI → Run
workflow**. Pull requests never run the release signing step.

## 3. Optional: build a signed APK locally (dev machine)

Requires JDK 17 and Gradle 8.14.3 (do not install on the VPS). Export an
absolute `ANDROID_KEYSTORE_PATH` (expand `$HOME`, not a quoted `~`):

```bash
export ANDROID_KEYSTORE_PATH="$HOME/.local/share/akram-hub-keys/akram-hub-release.jks"
export ANDROID_KEY_ALIAS="akram-hub"
read -rsp "Keystore/key password: " ANDROID_KEYSTORE_PASSWORD; echo
export ANDROID_KEYSTORE_PASSWORD
export ANDROID_KEY_PASSWORD="$ANDROID_KEYSTORE_PASSWORD"

cd android
gradle --no-daemon assembleRelease
```

Use `./gradlew` instead of `gradle` if you have a local Gradle wrapper script.
The signed APK is written to `android/app/build/outputs/apk/release/app-release.apk`
(if any of the four variables is missing, Gradle produces `app-release-unsigned.apk`).

## 4. Sideloading note

`app-debug.apk` and `app-release.apk` share `applicationId = "com.akramhub.music"`
but use different signing keys. Uninstall the debug build from the phone before
installing `app-release.apk` for the first time.
