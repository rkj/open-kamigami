# Open Kamigami

Open Kamigami is an unofficial, clean-room controller project for lawfully owned Kamigami-compatible BLE robots.

The goal is to document the robot protocol and provide independent controller implementations for modern platforms, including Linux/Steam-style desktop control and gamepad input.

## Status

This repository contains a Kotlin Multiplatform controller for Android and Linux,
with shared protocol and drive logic, native Android Bluetooth, and Linux BlueZ
Bluetooth. Android has touch and gamepad controls; Linux supports multiple robots
and gamepads. It remains a development controller pending release checks.

It does not include the original Android APK, decompiled source, firmware files,
graphics, sounds, or other proprietary assets.

## Downloads

The [development preview release](https://github.com/rkj/open-kamigami/releases/tag/v0.1.0-preview.1)
contains an installable Android APK, a portable Linux x86_64 app with Java bundled,
and SHA-256 checksums. The repository is currently private, so GitHub access is
required to download them. The APK uses development signing; this is not a Play
Store release or a fully validated production build.

For the portable Linux app, extract the archive and launch
`OpenKamigami/bin/OpenKamigami`. The existing local copy is built with
`scripts/package-linux`. From source, launch with `./run.sh`.

See [the architecture review](docs/architecture-review.md) for findings and remaining
work, and [the release guide](docs/release.md) for reproducible builds, Forgejo CI,
Linux packaging, and Google Play requirements.

## Protocol

See [docs/protocol.md](docs/protocol.md).

## Design And Roadmap

See [docs/architecture.md](docs/architecture.md) for the proposed app
architecture, platform strategy, tradeoffs, and product direction. See
[TODO.md](TODO.md) for the phased implementation checklist and pending
decisions.

The architecture is implemented with a shared Kotlin protocol/control layer,
native Android Bluetooth and touch/gamepad input, and Linux BlueZ plus SDL gamepad
input. The current Android UI uses native widgets; Linux uses Compose Material.
Android has a phone layout with system-bar/cutout insets, light/dark colors,
connection feedback and a fixed Stop & disconnect control. The desktop interface
remains a development screen. Android provides on-screen driving and Shoot/Shield buttons;
Linux driving currently requires a gamepad.

## Local Smoke Test

The current controller scans for robots,
connects over BLE, writes eye-color commands, can run the rainbow/flash light
show, and sends stop before disconnect when possible.

Status: confirmed on real hardware from both Android and Linux/BlueZ desktop.

### Android

Build the debug APK:

```sh
./gradlew :androidApp:assembleDebug
```

Build prerequisites: JDK 21, Android SDK platform 37.0 and build tools 37.0.0.
Set `ANDROID_HOME` to your SDK directory (or use an untracked `local.properties`).

Install it on a connected phone with USB debugging enabled:

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Open **Open Kamigami**, grant Bluetooth permissions, tap **Scan**, then
**Connect** (sets the eyes blue). The Android test app currently controls one robot and
also exposes **Rainbow** and **Flash** buttons for that connected robot. With a
connected Android gamepad, the left stick drives, right trigger/R1/A shoots IR,
and left trigger/L1/B activates a 3-second shield with a 10-second recharge.
The Android app shows local shots, hits taken, blocks, and shield status.
Touch users can also tap **Shoot** and **Shield** without a gamepad.

### Linux / Steam Deck

Run the desktop smoke-test app:

```sh
./run.sh
```

The desktop app talks directly to BlueZ over D-Bus. Bluetooth must be enabled
and the current user/session must be allowed to access the system Bluetooth
service. The desktop test app can connect the scanned robots and run the same
rainbow/flash light show from buttons.

Controller assignments are saved by robot Bluetooth ID in
`~/.config/open-kamigami/controller-assignments.properties`. The desktop app
restores matching assignments on reconnect and otherwise assigns the first free
controller when a robot connects.

Desktop controller mapping uses the left stick for drive, right trigger/RB/A
for IR shooting, and left trigger/LB/B for a timed shield. Incoming IR hits
rumble the assigned controller when the controller backend exposes vibration.
The desktop app attributes hits by matching incoming IR ids against recent
shots, then displays per-robot shots, hits, hits taken, blocks, and recent
battle events. First-pass synthetic shoot, hit, and shield sounds are enabled.

For controller input testing, run:

```sh
scripts/controller-probe 5
```

For terminal-based robot testing, run:

```sh
scripts/open-kamigami-tui
```

Useful CLI commands:

```text
scan
connect 0
connectall 5
color 255 0 0
blue
rainbow 3 2000
flash 5 1000
stop
disconnect
quit
```

When `connectall` has active robots, `color`, `blue`, `rainbow`, `flash`, and
`stop` apply to all connected robots. Otherwise they apply to the single robot
connected with `connect`.

For a multi-robot color rotation test:

```sh
./gradlew :desktopApp:rainbowTest
```

After the rainbow rotation completes, the test flashes all connected robots
white/off five times at one-second intervals.

Optional arguments are target robot count, rainbow repeats per color, period in
milliseconds, scan seconds, and connect attempts:

```sh
./gradlew :desktopApp:rainbowTest --args="6 3 2000 20 5"
```

## Legal Notice

This project is independent and unofficial. It is not affiliated with, endorsed by, sponsored by, or approved by Mattel, Dash Robotics, Kamigami, or any related rights holders.

The repository is intended for interoperability with lawfully owned devices. Do not use this project to distribute proprietary app binaries, firmware bundles, artwork, sounds, trademarks as branding, or copied source code from the original app.

See [LEGAL.md](LEGAL.md).

## License

MIT. See [LICENSE](LICENSE).
