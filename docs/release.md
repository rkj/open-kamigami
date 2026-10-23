# Android and Linux release plan

Reviewed 2026-10-22. Publish this independently written controller repository,
not the parent APK patcher or its local APKs, assets, firmware, or signing keys.
The existing GitHub remote is `git@github.com:rkj/open-kamigami.git`.

The maintainer has confirmed that the intended destination is a **public app**
and that a Google Play developer account already exists. Account registration is
therefore not an outstanding task. Console access, the app record, production
eligibility, upload signing, and release checks still need verification. Use
[the listing draft](play-store-listing.md) when preparing the Console entry.
The support/privacy email has been supplied separately for Play use. The maintainer
will handle Play Console directly; browser interaction requires an explicit request.

## Reproduce the build

Use JDK 21, the checked-in Gradle wrapper, Android SDK platform 36 and build tools
36.0.0. Set `ANDROID_HOME` to your SDK; do not commit `local.properties`.
Linux packaging also needs `fakeroot` and `dpkg-deb`. The desktop runtime needs
BlueZ, an enabled BLE adapter, a graphical desktop, and permission to use the
system Bluetooth D-Bus service. Do not run the controller as root.

On Bazzite/Fedora/SteamOS, build the portable app with its bundled Java runtime:

```sh
scripts/package-linux
tar -xzf build/distributions/open-kamigami-linux-x86_64.tar.gz -C /your/chosen/folder
/your/chosen/folder/OpenKamigami/bin/OpenKamigami
```

The tarball is for Linux x86_64 and needs no Debian package manager or system Java
installation. Graphics, Bluetooth permissions, and controller native-library
dependencies still need validation on the destination machine. It is suitable
for testing on the current Bazzite host without changing the immutable OS.

```sh
./gradlew :shared:jvmTest :androidApp:lintDebug :androidApp:assembleDebug :androidApp:bundleRelease :desktopApp:packageDeb
```

Outputs (ignored by Git):

- Phone test installer: `androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
- Play upload bundle: `androidApp/build/outputs/bundle/release/androidApp-release.aab`.
  This is **unsigned** unless upload signing is configured as described below.
- Linux installer: `desktopApp/build/compose/binaries/main/deb/`.
  Debian/Ubuntu packaging does not imply SteamOS compatibility. On other Linux
  distributions use `./run.sh` with a suitable JDK; validate native controller
  libraries and graphics support on each intended device.

GitHub Actions runs these checks on pushes to main and pull requests and keeps
test builds as workflow artifacts. These are development builds, not a public
GitHub release or a Play production release. CI has no signing credentials and
does not publish to Play.

## First family test

Start with the debug APK and the Linux controller. The repository records earlier
successful eye-color/BLE smoke tests on Android and Linux. Changes made during
this review still need the following real-device checks:

- Scan, connect, change eyes, drive forward/reverse/turn, release immediately.
- Verify stop on touch cancellation, Home, screen lock, focus loss, controller
  removal, disconnect, and app exit. A severed radio link cannot deliver a stop;
  verify the robot firmware's own behavior when the link drops.
- Disable Bluetooth, deny permission, turn the robot off during connection,
  reconnect, and repeat. Check Android 7–11 and Android 12–16 permission paths.
  Confirm robot discovery with `neverForLocation`, which Android documents may
  filter some BLE advertisements.
- Use Android touch controls without a gamepad; verify Shoot and Shield too.
- Test two Linux controllers with two robots and verify independent assignment.
- Compare repeated IR hits with both platforms. Linux currently polls the latest
  notification value and can miss repeated identical or closely spaced packets.
- Install the Linux package on a clean supported Debian/Ubuntu machine.
- Extract the portable tarball and test it on Bazzite/Steam Deck, including
  launching it as a non-Steam game if that is the intended play environment.

## Google Play prerequisites

As of this review, new phone/tablet apps must target API 36. This app already does.
New Play apps use Android App Bundles and Play App Signing. Use a developer-owned
upload key; never upload the original app or reuse its identity or assets.

To sign locally, supply all four environment variables through a private local
environment or a secret manager:

- `KAMIGAMI_KEYSTORE`: absolute path to the upload keystore outside Git.
- `KAMIGAMI_STORE_PASSWORD`: keystore password.
- `KAMIGAMI_KEY_ALIAS`: upload key alias.
- `KAMIGAMI_KEY_PASSWORD`: upload key password.

Then run `./gradlew :androidApp:bundleRelease` and verify with
`jarsigner -verify androidApp/build/outputs/bundle/release/androidApp-release.aab`.
Without the variables, the release bundle remains unsigned deliberately.
Keep signing configuration and caches private, and securely back up the key.
Never paste passwords into issues, chat, or committed files.

Before the first upload:

- Use the confirmed application ID `me.kamyk.openkamigami` and confirm the
  developer identity and store title. Set a release version name and increase
  `versionCode` on every subsequent Play upload.
- Finish developer-account verification and create the app in Play Console.
- Supply an original launcher/store icon, feature graphic, phone screenshots,
  support contact, and accurate listing. Clearly describe the requirement for a
  compatible physical robot and the unofficial project status.
- Publish a public privacy-policy URL, add it inside the app, and complete Data
  safety, content rating, ads declaration, app access, and target audience forms.
  The current Android manifest has no Internet permission, ads, or analytics.
  Confirm the final bundle and dependencies before declaring no data collection.
- Declare the real target audience. Because this is intended for children too,
  review the Families policy rather than declaring an adult audience to avoid it.
  Decide how the older-Android location permission fits the final child audience
  and discovery approach before submitting.
- Upload a signed AAB to internal testing first and perform the device checks.
  Personal accounts created after 2023-11-13 generally need at least 12 testers
  opted into closed testing for 14 consecutive days before applying for production
  access. Internal testing alone does not fulfill that requirement.
- Submit the completed release for Google's review. A successful local build is
  not evidence of Play acceptance or of robot behavior on a physical device.

The developer account exists, but an authenticated Play Console session and
upload signing credentials were not available during this review. Do not
describe the app as published until Console confirms the release.

Official references:

- [Play target API requirements](https://support.google.com/googleplay/android-developer/answer/11926878)
- [Android App Bundles](https://developer.android.com/guide/app-bundle)
- [Play App Signing](https://developer.android.com/studio/publish/app-signing)
- [Personal-account testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
- [Target audience and content](https://support.google.com/googleplay/android-developer/answer/9867159)
- [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)

## Play automatic protection compatibility

The application minimum SDK is 24 (Android 7.0) because Play Console rejected
the original SDK-23 bundle when automatic protection was enabled. Replacement
uploads start at version code 2; keep the same recorded upload-signing identity.
