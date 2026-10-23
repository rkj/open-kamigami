# Open Kamigami Architecture Design

Status: original design, with release preparation added 2026-10-22. See the
[implementation review](architecture-review.md) for current findings and the
[release guide](release.md) for Android/Linux distribution requirements.

Open Kamigami is an unofficial, clean-room controller for lawfully owned
Kamigami-compatible BLE robots. The first implementation should prove the same
basic control path on modern Android and on a Linux/Steam Deck desktop app
before polishing either platform.

## Inputs

- Protocol facts are documented in [protocol.md](protocol.md).
- The public
  [portfolio page for the original app](https://overdesigned.net/portfolio/kamigami.html)
  describes the product goal as a fast, fun insect-inspired robot experience
  with mobile control and a kid-friendly tone. The original app also included a
  visual programming mode, but Open Kamigami will not recreate that part.
- This repository must remain independent. Do not copy original source,
  decompiled code, artwork, sounds, videos, logos, firmware, or APK contents.

## Goals

- Control a robot from a modern Android device.
- Control a robot from Linux and Steam Deck style devices.
- Support one robot at a time on Android.
- Support multiple robots controlled by multiple controllers on the Steam/Linux
  desktop app after the single-robot smoke test works.
- Prove a minimal shared hardware path on both Android and Linux/Steam Deck:
  scan, connect, discover services, write an eye-color command, and stop before
  disconnect.
- Support keyboard and standard gamepad control before any Steam-specific input
  integration.
- Keep the BLE protocol layer small, tested, and independent from UI code.
- Preserve the spirit of the original app: playful direct driving, lights,
  robot status, and approachable controls.
- Use a fresh, distinct visual identity with Material Design components where
  practical.
- Make the app useful without an account, cloud service, or proprietary assets.

## Non-Goals

- Exact recreation of the original app UI or art direction.
- Bundling the original APK, firmware, graphics, videos, sounds, or trademarks
  as branding.
- Firmware updates in the first release.
- Visual programming, block editors, rule editors, or saved behavior programs.
- Steam store publishing in the first release.
- Publishing the original or patched proprietary APK. The independent controller
  is being prepared for GitHub and Google Play; release checks remain required.
- Multi-robot Android control.
- Classroom management features such as rosters, lessons, accounts, or cloud
  sharing.
- Raw packet console in normal release builds.

## Recommended Stack

Use Kotlin Multiplatform with Compose Multiplatform.

Rationale:

- The robot protocol, connection state, drive mapping, input model, and most UI
  state can be shared between Android and desktop.
- Kotlin is a native fit for Android BLE APIs.
- Compose gives one mental model for Android and desktop UI without forcing a
  web runtime.
- Desktop JVM keeps Linux packaging and Steam Deck experiments practical.
- Platform-specific BLE implementations can remain isolated behind a shared
  interface.

Tradeoffs:

- Kotlin Multiplatform adds Gradle and multiplatform complexity.
- Linux BLE support will need platform-specific BlueZ D-Bus work. Keep it
  behind `RobotTransport` so a helper process remains a replaceable adapter if
  packaging or permissions demand it later.
- Steam Input is not a first-class Kotlin API, so Steam-specific support should
  be an adapter added after generic gamepad control works.
- Compose Multiplatform is a stronger fit for app UI than game engines, but
  this project is mostly controller UI and light animation, not 3D gameplay.

Alternatives considered:

| Stack | Strength | Reason not recommended first |
| --- | --- | --- |
| Native Android + separate desktop app | Simple Android path | Duplicates protocol, state, and UI decisions |
| Flutter | Good cross-platform UI | Android BLE and Linux BLE still require native plugins; Kotlin is closer to Android internals |
| React Native / Electron | Large ecosystem | BLE and gamepad paths become bridge-heavy; desktop app is heavier |
| Rust core + native UIs | Excellent protocol core | Higher upfront cost for Android and Compose integration |
| C++ / Qt | Strong desktop story | Less pleasant Android BLE work and higher contribution barrier |

## Proposed Repository Shape

```text
open-kamigami/
  androidApp/              Android application shell and permissions
  desktopApp/              Compose Desktop application shell
  shared/
    src/commonMain/        Protocol, domain, use cases, UI state
    src/commonTest/        Protocol and state-machine tests
    src/androidMain/       Android BLE transport
    src/jvmMain/           Desktop BLE and input adapters
  docs/
    architecture.md
    protocol.md
```

## Core Boundaries

### Protocol Layer

Owns UUID constants, command encoding, notification decoding, and packet-level
tests. It should not know about Android, BlueZ, Compose, or gamepads.

Initial API shape:

```kotlin
data class MotorPower(val left: Float, val right: Float)
data class EyeColor(val red: UByte, val green: UByte, val blue: UByte)

object KamigamiProtocol {
    fun directDrive(power: MotorPower): ByteArray
    fun stopDrive(): ByteArray
    fun eyeColor(color: EyeColor): ByteArray
}
```

### BLE Transport Layer

Owns scanning, connecting, notification setup, reads, writes, and disconnects.
All GATT operations must be queued. The shared app should talk to an interface,
not to Android or BlueZ directly.

Initial API shape:

```kotlin
interface RobotTransport {
    val events: Flow<RobotEvent>
    suspend fun scan(): Flow<RobotAdvertisement>
    suspend fun connect(id: RobotId)
    suspend fun writeCommand(bytes: ByteArray)
    suspend fun disconnect()
}
```

### Session Layer

Owns the user-facing robot state machine: idle, scanning, connecting,
discovering services, ready, reconnecting, disconnected, and failed. Model this
as one `RobotSession` per connected robot. Android should create at most one
session. Desktop should eventually host multiple sessions and stop each robot
independently on controller disconnect, app focus loss, or transport failure.

### Control Mapping Layer

Converts input intentions into motor commands. It should support touch joystick,
keyboard, and generic gamepad first. Steam Input can be a later adapter that
emits the same input model.

Initial input model:

```kotlin
data class DriveIntent(
    val forward: Float,
    val turn: Float,
    val boost: Boolean = false
)
```

Desktop multi-robot control should add an assignment layer rather than changing
the drive model:

```kotlin
data class ControlAssignment(
    val controllerId: ControllerId,
    val robotId: RobotId
)
```

### UI Layer

Compose screens consume state from shared view models/use cases and emit user
intents. UI should remain replaceable; protocol and transport logic should be
testable without launching a UI. Use Compose Material 3 components where they
fit: buttons, dialogs, sliders, switches, segmented controls, lists, navigation,
status surfaces, and color controls. Custom controls are appropriate for
robot-specific affordances such as a joystick, controller assignment grid, or
live connection indicator.

Visual direction:

- Fresh and distinct from the original app.
- Same principles: quick connection, clear state, approachable language, large
  controls, immediate feedback.
- No copied layouts, artwork, logos, sounds, or brand styling from the original
  app.
- Material-based structure with an independent color system, typography, icon
  set, and app name/mark.

## Product Surface

Smoke-test milestone:

- Android app with one scan/connect flow and one command button.
- Linux/Steam Deck desktop app with one scan/connect flow and one command
  button.
- Shared eye-color command encoder used by both platforms.
- Stop command sent before disconnect when possible.
- Minimal UI is acceptable; logs and visible hardware behavior matter more than
  layout at this stage.
- Success means both platforms can connect to the robot control service and
  write an eye-color command through the robot command characteristic.

Initial screens:

- Robot browser: scan, identify nearby robots, connect, reconnect, forget.
- Drive: arcade drive by default, tank drive as an advanced/debug option, stop
  button, battery, connection status, eye color control.
- Debug: raw service status, firmware revision, battery reads, packet log,
  safe preset commands, and manual hex writes for development builds only.
- Settings: input sensitivity, handedness, drive mode, reconnect behavior.

Later screens:

- Controller profiles for touch, keyboard, and gamepad layouts.
- Calibration for motor trim, joystick dead zones, and maximum speed.
- Input test view for gamepads and Steam Deck controls.
- Desktop robot/controller assignment view for mapping controller 1 to robot A,
  controller 2 to robot B, and so on.

## Original App Design Lessons

The public design write-up emphasizes that the original app was tested with
children and used simple language for robot behavior. Open Kamigami is not
rebuilding the visual programming feature, but the reusable control-design
lesson is still the product posture:

- Use concrete robot verbs instead of technical BLE terms in the normal UI.
- Keep the first successful path short: scan, connect, drive.
- Keep advanced diagnostics available, but out of the primary driving flow.
- Favor immediate feedback and forgiving controls over dense configuration.

## Controls Direction

The app should be a controller first. It should make a robot easy to find,
connect, drive, stop, and personalize with lights. Any future automation should
be treated as a separate product decision, not as an implied roadmap item.

Control modes:

- Arcade drive: one stick or touch joystick controls forward/reverse plus turn.
- Tank drive: independent left/right motor values for debugging and advanced
  users.
- Preset actions: stop, eye color shortcuts, optional spin/dance-style commands
  only if they are just immediate controls, not saved programs.

Recommended first version:

- Arcade drive as the default.
- Tank drive as an advanced/debug option.
- Touch controls on Android.
- Keyboard and generic gamepad controls on desktop.
- Emergency stop available on every control screen.

## Platform Plan

### Android

Android is one half of the first real BLE target. The existing patched APK has
already proven the robots still work from Android, so this platform is the
lower-risk side of the dual smoke test.

Android-specific concerns:

- Runtime permissions for Android 12 and newer: `BLUETOOTH_SCAN`,
  `BLUETOOTH_CONNECT`, and location only when needed by older API levels.
- Foreground/background behavior must send stop-drive when the app pauses.
- GATT status `133` and flaky reconnects must be treated as expected failures.
- Android should remain single-robot. It may remember multiple discovered
  robots, but only one active control session should exist at a time.

### Linux / Steam Deck

Linux/Steam Deck is the other half of the first real BLE target. This is the
harder side and should be addressed before investing heavily in polished Android
controls. The first desktop build can be a small Compose app launched directly
or added to Steam as a non-Steam game.

Linux-specific concerns:

- Use direct BlueZ D-Bus from the Kotlin/JVM desktop app first, likely through
  `dbus-java`.
- Implement this as a `RobotTransport` adapter so a helper process or other BLE
  backend can replace it later without changing shared app behavior.
- The minimum BlueZ path is adapter discovery, device connection, GATT service
  discovery, and `GattCharacteristic1.WriteValue` for the robot command
  characteristic.
- BlueZ access and permissions vary by distribution.
- D-Bus APIs may require packaging and capability notes.
- Some users will run from desktop mode, some from Steam Big Picture / Gaming
  Mode.
- The first milestone does not require gamepad input; it only needs real BLE
  scan/connect/write behavior.
- After single-robot desktop BLE works, the desktop app should support multiple
  active robot sessions and a controller-to-robot assignment screen.

### Steam Input

Steam Input should be treated as an optional adapter, not the foundation. The
shared app should define actions such as drive, turn, boost, lights, stop, and
connect. A future Steam adapter can map Steam controller handles into
controller IDs, then route action handles into the `DriveIntent` and command
intents for each assigned robot.

## Reliability And Safety

- Send stop packets when drive input returns to neutral.
- Send stop packets when the app loses focus, the screen locks, or a window
  closes.
- Send stop before disconnect when possible.
- Rate-limit motor writes to avoid overwhelming BLE.
- Queue GATT operations.
- Show connection loss immediately in the UI.
- Prefer fail-stopped behavior over trying to continue stale commands.
- Keep manual hex writes out of release builds.
- In development builds, put raw writes behind an explicit warning and prefer
  safe preset commands such as eye color and stop.

## Testing Strategy

Start with tests that do not need hardware:

- Protocol byte encoding tests.
- Motor scaling tests, including negative values and clamping.
- Session state-machine tests.
- Drive input mapping tests.
- Safety tests for stop-on-release, focus loss, disconnect, and command
  rate-limiting.

Then add hardware-assisted checks:

- Android scan discovers a robot. Confirmed on real hardware.
- Android connect discovers expected services and characteristics. Confirmed on
  real hardware.
- Android writes an eye-color command and sends stop before disconnect.
  Confirmed on real hardware.
- Linux/Steam Deck scan discovers a robot. Confirmed on real hardware through
  BlueZ D-Bus.
- Linux/Steam Deck connect discovers expected services and characteristics.
  Confirmed on real hardware through BlueZ D-Bus.
- Linux/Steam Deck writes the same eye-color command and sends stop before
  disconnect. Confirmed on real hardware through the desktop CLI.
- Desktop can eventually keep two robot sessions active and route two
  controllers to different robots.
- Stop packet halts motion.
- Eye color command changes LEDs.
- Battery read returns a plausible value.
- Disconnect/reconnect recovers.

## Open Decisions

No open planning decisions are currently blocking the initial implementation.
Future decisions should be added here as implementation exposes real tradeoffs.

## References

- [BlueZ Adapter D-Bus API](https://manpages.debian.org/unstable/bluez/org.bluez.Adapter.5.en.html)
- [BlueZ Device D-Bus API](https://manpages.debian.org/testing/bluez/org.bluez.Device.5.en.html)
- [BlueZ GATT Characteristic D-Bus API](https://manpages.debian.org/testing/bluez/org.bluez.GattCharacteristic.5.en.html)
- [dbus-java](https://github.com/hypfvieh/dbus-java)
- [Steam Input API](https://partner.steamgames.com/doc/api/isteaminput)
