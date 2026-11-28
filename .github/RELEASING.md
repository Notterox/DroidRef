# Building and releasing

Two GitHub Actions workflows live in `.github/workflows/`:

- **Build** (`build.yml`) runs the unit tests and builds a debug APK on every push to `master`, on pull requests, and on demand (Actions › Build › Run workflow). Download the APK from the run's **Artifacts**.
- **Release** (`release.yml`) runs when you push a `v*` tag. It builds a signed release APK and publishes a GitHub Release with the APK attached.

On a fork, Actions are off until you enable them in the repository's **Actions** tab.

## One-time setup: the signing key

Android only installs an update if it is signed with the same key as the installed app, so create the key once and keep it safe. Losing it means users must uninstall to update.

1. Create a keystore (any machine with a JDK):

   ```bash
   keytool -genkeypair -v -keystore droidref-release.jks -alias droidref \
     -keyalg RSA -keysize 4096 -validity 10000
   ```

   Keep `droidref-release.jks` and its passwords somewhere safe, outside the repo.

2. Base64-encode it:

   ```bash
   base64 -w0 droidref-release.jks > keystore.b64        # Linux / Git Bash
   ```

   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("droidref-release.jks")) | Out-File -Encoding ascii keystore.b64
   ```

3. In the repository on GitHub, under **Settings › Secrets and variables › Actions**, add these secrets:

   | Secret | Value |
   |---|---|
   | `DROIDREF_KEYSTORE_BASE64` | the contents of `keystore.b64` |
   | `DROIDREF_KEYSTORE_PASSWORD` | the keystore password |
   | `DROIDREF_KEY_ALIAS` | `droidref`, or the alias you chose |
   | `DROIDREF_KEY_PASSWORD` | the key password |

   Then delete `keystore.b64`.

## Making a release

```bash
git tag v1.2.0
git push origin v1.2.0
```

The release gets version name `1.2.0`, a version code of 100 plus the workflow's run number (so each release is higher than the last), and notes generated from the commits since the previous tag.

## Signing a release locally

Set the same environment variables the workflow uses, then build:

```bash
export DROIDREF_KEYSTORE=/path/to/droidref-release.jks
export DROIDREF_KEYSTORE_PASSWORD=...  DROIDREF_KEY_ALIAS=droidref  DROIDREF_KEY_PASSWORD=...
./gradlew assembleRelease -PversionName=1.2.0 -PversionCode=200
```

Without `DROIDREF_KEYSTORE`, `assembleRelease` produces an unsigned APK.
