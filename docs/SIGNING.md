# Ami — release signing

The release-signing keystore is **not in git**. It lives at `keystore/ami-release.keystore` in the working tree and is excluded via `.gitignore`. Passwords live next to it in `keystore/ami-release.passwords`.

If you lose this keystore, **you lose the ability to ship updates that install over existing v0.x.y** — Android rejects upgrades whose signing cert does not match. There is no workaround: users would have to uninstall and reinstall fresh. So back it up.

## Cert fingerprint (v0.1.0)

| Field | Value |
|---|---|
| Owner | `CN=Ami, OU=ReverserID, O=Reverser.ID, C=ID` |
| SHA-256 | `879118e40cbec7bc92a00b8bf00b71cd0318f22af28bb6e842d7c40edc975a2b` |
| SHA-1   | `67247c82c8a34b9269366702d8708f754c1c278c` |
| Key | RSA 4096, valid 100 years |

Anyone can verify an Ami APK with:

```bash
$ANDROID_HOME/build-tools/36.0.0/apksigner verify --print-certs Ami-v0.1.0.apk
```

The SHA-256 must match the value above. LSPosed-modules-repo uses this fingerprint to bind future versions to this publisher.

## Backup the keystore

```bash
# back up to a secure location off the dev machine
tar -czf ~/secure/ami-keystore-$(date +%F).tar.gz keystore/
# recommended: also print to paper and put in a safe, or sync to 1Password / Bitwarden as a file attachment
```

Never check `keystore/` into git. The top-level `.gitignore` already excludes it.

## Regenerate (only if lost AND no users have v0.1.0 installed yet)

```bash
rm -rf keystore
mkdir keystore
STORE_PASS=$(openssl rand -hex 16)
printf 'storePassword=%s\n' "$STORE_PASS" > keystore/ami-release.passwords
chmod 600 keystore/ami-release.passwords

keytool -genkeypair \
  -keystore keystore/ami-release.keystore \
  -alias ami \
  -keyalg RSA -keysize 4096 -validity 36500 \
  -storepass "$STORE_PASS" \
  -keypass "$STORE_PASS" \
  -dname "CN=Ami, OU=ReverserID, O=Reverser.ID, C=ID"
```

Then update the SHA-256 fingerprint above.

## Rebuild a release APK

```bash
./gradlew :app:assembleRelease
# → app/build/outputs/apk/release/app-release.apk
```

`app/build.gradle.kts` auto-detects `keystore/ami-release.keystore` and uses it when present; falls back to the debug key when it is not (useful for first-time CI on a fresh clone).
