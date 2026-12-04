# Android signing key

The Android APK in every MobiDeck Beta release is signed with one team key. Android only installs an
update when it is signed with the same key as the installed app, so **this key must never be lost or
changed**. The same key will be the Play Store upload key later.

- Locally it lives in `MobiDeck/keystore/` (git-ignored, never committed).
- In CI it lives in four repository secrets, read only by `.github/workflows/mobideck-release.yml`.

## 1. Generate the key (once)

Run from `MobiDeck/`:

```sh
mkdir -p keystore
keytool -genkeypair -v \
  -keystore keystore/mobideck-release.jks \
  -storetype PKCS12 \
  -alias mobideck \
  -keyalg RSA -keysize 4096 \
  -validity 10000 \
  -dname "CN=MobiDeck, O=YouDroid"
```

keytool asks for a password. Use a strong one and store it in your password manager. With PKCS12, the
key password is the same as the store password.

## 2. Local config (for building signed APKs on your Mac)

Create `keystore/keystore.properties`:

```properties
storeFile=mobideck-release.jks
storePassword=YOUR_PASSWORD
keyAlias=mobideck
keyPassword=YOUR_PASSWORD
```

`./gradlew :androidApp:assembleRelease` then writes a signed
`androidApp/build/outputs/apk/release/androidApp-release.apk`.

## 3. Back it up

Copy `keystore/mobideck-release.jks` and the password to your password manager or another safe place
outside this machine. If the key is lost, nobody can ever update the installed app again.

## 4. Give CI the key (GitHub secrets)

Run from `MobiDeck/`:

```sh
base64 -i keystore/mobideck-release.jks | gh secret set MOBIDECK_ANDROID_KEYSTORE_BASE64 --repo a-najar/MobiDeck
gh secret set MOBIDECK_ANDROID_KEYSTORE_PASSWORD --repo a-najar/MobiDeck   # paste the password when asked
gh secret set MOBIDECK_ANDROID_KEY_ALIAS --repo a-najar/MobiDeck --body mobideck
gh secret set MOBIDECK_ANDROID_KEY_PASSWORD --repo a-najar/MobiDeck       # same password
```

The release job refuses to build the APK when these secrets are missing.

## 5. Publish a beta

```sh
git tag mobideck-beta-1.0.5
git push git@github.com:a-najar/MobiDeck.git mobideck-beta-1.0.5
```

The tag starts `mobideck-release`, which publishes the DMG, MSI and APK as a pre-release. For the next
release, use the next number (1.0.6 …). The APK's versionCode comes from the tag, so each release
updates the previous one.
