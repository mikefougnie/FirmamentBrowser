# Signing

Android only installs an update over an existing app if both are signed with the **same key**.

`firmament-test.jks` is a **public test key** (password `firmament-test`, alias `firmament`) so that
every GitHub build can update the previous one. Because it's public, anyone could sign an APK
that installs over a test build, so only install Firmament APKs from this repository's Releases.

## Using your own private key (recommended before sharing the app)
1. Create a key: `keytool -genkeypair -keystore my.jks -alias firmament -keyalg RSA -keysize 2048 -validity 10000`
2. In GitHub: **Settings → Secrets and variables → Actions → New repository secret**, add:
   - `FIRMAMENT_KEYSTORE_B64`: the output of `base64 -w0 my.jks`
   - `FIRMAMENT_KEYSTORE_PASSWORD`, `FIRMAMENT_KEY_ALIAS`, `FIRMAMENT_KEY_PASSWORD`
3. The next build uses your key. Uninstall the test-key build once, then updates work as normal.
