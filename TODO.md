# Open Kamigami TODO

This file tracks the implementation plan and the decisions still being
interviewed. Keep completed work checked off, and keep uncertain choices marked
as decisions instead of silently baking them into code.

## Phase 0: Planning And Project Shape

- [x] Document clean-room repository boundaries.
- [x] Document known BLE protocol facts.
- [x] Choose a recommended cross-platform architecture.
- [x] Capture original app design lessons from public material.
- [x] Decide visual programming is out of scope.
- [x] Confirm first real platform target: dual Android plus Linux/Steam Deck
  smoke test.
- [x] Confirm first smoke-test command: eye color plus stop-before-disconnect.
- [x] Confirm first drive-control model: arcade-first with tank support.
- [x] Confirm robot scope: Android single-robot, Steam/Linux multi-robot with
  multiple controllers.
- [x] Confirm desktop/Linux BLE approach: direct BlueZ D-Bus behind
  `RobotTransport`.
- [x] Confirm debug console: dev-only packet log, safe presets, and guarded hex
  writes.
- [x] Confirm visual direction: fresh identity, same principles, Material
  components where practical.
- [x] Confirm build/distribution scope: local phone and PC builds first;
  GitHub and Google Play preparation authorized on 2026-10-22.

## Phase 1: Shared Core

- [x] Create Gradle/Kotlin Multiplatform project structure.
- [x] Add `shared` module.
- [x] Implement protocol constants.
- [x] Implement command encoders for stop, direct drive, and eye color.
- [x] Add unit tests for command byte output.
- [x] Add motor scaling, clamping, and signed byte tests.
- [ ] Define full robot connection/session states.
- [x] Model initial smoke-test session.
- [x] Define platform-neutral `RobotTransport`.
- [x] Define platform-neutral controller IDs and controller-to-robot
  assignments.
- [x] Add fake Android in-memory transport for instrumentation UI tests.
- [x] Add command scheduler with rate limiting and stop-on-idle behavior.

## Phase 2: Dual Hardware Smoke Test

- [x] Add minimal Android app module.
- [x] Add minimal Compose Desktop app module.
- [x] Add interactive desktop CLI smoke tester.
- [x] Add multi-robot desktop rainbow color test.
- [x] Expose rainbow and flash controls through the shared session layer.
- [x] Implement Android BLE scanner.
- [x] Implement Android GATT connection and service discovery.
- [x] Implement enough Android queued writes to send an eye-color command.
- [x] Add direct BlueZ D-Bus desktop transport behind `RobotTransport`.
- [x] Implement Linux BLE scanner.
- [x] Implement Linux BLE GATT connection and service discovery.
- [x] Implement enough Linux queued writes to send an eye-color command.
- [x] Use the same shared command encoder from both apps.
- [x] Send eye-color command from both apps.
- [x] Expose rainbow and flash commands in Android, desktop app, and TUI.
- [x] Send stop command before disconnect from both apps.
- [x] Show connection status and last command result in both apps.
- [x] Build Android debug APK locally.
- [x] Compile desktop app locally.
- [ ] Add development-only packet log for smoke-test writes.
- [x] Test Android scan/connect/write on a real robot.
- [x] Test Linux/Steam Deck scan/connect/write on a real robot.

## Phase 3: Android MVP

- [x] Expand Android app from smoke-test shell with phone-sized controls, insets and fixed Stop.
- [x] Request Android 12+ Bluetooth permissions when scanning, with denial guidance.
- [ ] Request legacy location permission only where required for scanning.
- [ ] Enforce one active Android robot session.
- [x] Enable robot notification characteristic.
- [ ] Implement queued descriptor writes, reads, and command writes.
- [ ] Add dev-only debug screen with safe preset commands and guarded hex
  writes.
- [ ] Build robot browser screen.
- [x] Build drive screen with touch input and stop button.
- [ ] Build eye color controls.
- [ ] Show battery and connection status.
- [ ] Send stop packets on input release, pause, disconnect, and app close.
- [ ] Test on a real robot.

## Phase 4: Desktop MVP

- [ ] Expand Compose Desktop app from smoke-test shell.
- [ ] Build desktop robot browser using real BLE transport.
- [ ] Build desktop drive screen using keyboard input.
- [ ] Add dev-only desktop debug screen with safe preset commands and guarded
  hex writes.
- [x] Add SDL GameController input adapter.
- [x] Add controller-to-robot assignment model.
- [x] Add desktop UI for assigning controllers to robots.
- [x] Add IR attack and shield input from assigned controllers.
- [x] Rumble assigned controller on incoming IR hit.
- [x] Show battle score and inferred hit attribution in desktop app.
- [x] Add timed shield duration and recharge.
- [x] Add first-pass shoot, hit, and shield sound effects.
- [ ] Support two active robot sessions with independent stop behavior.
- [ ] Package local Linux build for Steam Deck testing.
- [ ] Test in desktop mode.
- [ ] Test launch from Steam with controller mapping.
- [ ] Add true Steam Input backend for Steam action sets, Deck controls, and
  Steam Controller-specific features if SDL virtual controller behavior is not
  enough.
- [x] Test simultaneous color writes to multiple robots from desktop.
- [ ] Stabilize stale BlueZ device handling when scanned devices disappear
  before connect.
- [ ] Test two controllers driving two robots from Steam.

## Phase 5: Controller Polish

- [ ] Define independent Material-based design system.
- [ ] Choose app name/mark, color system, typography, and icon style without
  copying original assets.
- [ ] Add controller profiles for touch, keyboard, and gamepad layouts.
- [ ] Add joystick dead zone and sensitivity settings.
- [ ] Add motor trim calibration.
- [ ] Add maximum speed limit setting.
- [ ] Add input test view for gamepads and Steam Deck controls.
- [ ] Add optional immediate action buttons such as spin or blink if supported by
  direct commands.
- [ ] Test control feel with a real robot on phone, Linux desktop, and Steam
  Deck.

## Phase 6: Local Builds And Docs

- [x] Replace Android development UI with Open Kamigami branding and an original launcher icon.
- [ ] Replace desktop development UI with independent project branding.
- [ ] Add onboarding for permissions and Bluetooth troubleshooting.
- [ ] Add hardware compatibility notes.
- [ ] Add contributor guide.
- [x] Add local Android install instructions.
- [x] Add local desktop run instructions.
- [x] Add local signed Android debug build process.
- [x] Add local signed Android release build process (environment-based upload key).
- [x] Add local Linux/Steam Deck run-from-source process.
- [x] Add Linux desktop packaging configuration and CI.
- [ ] Validate packaged app on Bazzite/Steam Deck and a clean Debian/Ubuntu system.
- [ ] Complete the Google Play checklist in `docs/release.md` and publish after
  real-device testing, account setup, signing, and store review.

## Decision Log

### 2026-10-22: GitHub And Google Play Preparation

The maintainer requested GitHub and Play Store distribution and an Android/Linux
architecture review for family play. This supersedes the original local-only
distribution scope below. Keep the independent controller separate from the APK
patcher. The maintainer subsequently confirmed a public app is intended and a
Play developer account already exists. Prepare CI and reproducible packages;
complete hardware testing before public rollout. Track Console access, signing,
audience/privacy, and hardware checks in `docs/release.md`.

### 2026-05-25: Recommended Architecture

Recommendation: Kotlin Multiplatform with Compose Multiplatform.

Reasoning: Kotlin gives the cleanest Android BLE path while still allowing the
protocol, state machine, controller mapping, input model, and much of the UI to
be shared with a desktop JVM app. Linux BLE and Steam Input remain platform
adapters instead of forcing the whole app into a lowest-common-denominator
framework.

Tradeoff: This accepts Gradle and multiplatform complexity in exchange for less
duplicated product logic across Android and desktop.

### 2026-05-25: First Real Target

Decision: The first real hardware target is a dual-platform smoke test on
Android and Linux/Steam Deck.

Reasoning: The Linux/Steam Deck path is the harder and riskier part, so it
should not be postponed behind a polished Android app. The first useful proof is
small: both platforms should scan, connect, discover the robot service, and
write the same shared eye-color command. The UI can be minimal until that
works.

### 2026-05-25: First Smoke-Test Command

Decision: The dual-platform smoke test sends an eye-color command, and both
apps send stop before disconnect when possible.

Reasoning: Eye color is safe and visibly confirms the write worked. A drive
command can surprise the user or move the robot off a table. Stop should still
be implemented immediately because it is the safety command every later control
flow needs.

### 2026-05-25: First Drive Model

Decision: Support both arcade and tank drive in the shared control layer, with
arcade drive exposed first in the main UI.

Reasoning: Arcade drive maps better to a phone joystick and Xbox-style stick.
Tank drive remains useful as an advanced/debug mode because it maps directly to
the robot's left/right motor packet.

### 2026-05-25: Multi-Robot Scope

Decision: Android remains single-robot. The Steam/Linux desktop app should
eventually support multiple active robots controlled by multiple controllers.

Reasoning: Android is most useful as a quick one-phone-one-robot controller.
Steam is where multi-controller play makes sense, but that should be layered on
top of the single-robot desktop BLE path. The shared core should still model
multiple sessions so desktop support does not require a later rewrite.

### 2026-05-25: Linux BLE Approach

Decision: Use direct BlueZ D-Bus from the Kotlin/JVM desktop app first, behind
the shared `RobotTransport` interface.

Reasoning: BlueZ exposes discovery, device connection, GATT service discovery,
and characteristic writes over D-Bus, so a separate helper process is not needed
for the first implementation. Keeping the code behind `RobotTransport` preserves
the option to replace it with a helper process later if Steam Deck packaging,
D-Bus permissions, or distribution differences make direct access painful.

### 2026-05-25: Raw Packet Console

Decision: Development builds should include a raw packet console. Release builds
should hide it.

Reasoning: A packet log and safe preset commands will speed up protocol
validation on real hardware. Manual hex writes are useful while discovering edge
cases, but they can send unknown motor or configuration commands, so they should
be guarded by an explicit warning and kept out of normal user builds.

### 2026-05-25: Visual Direction

Decision: Use a fresh and distinct visual identity. Preserve the original app's
control principles, not its art direction. Use Material Design components where
practical.

Reasoning: A distinct UI keeps the project clean-room and easier to maintain.
Material components give the Android and desktop apps a consistent, accessible
baseline while leaving room for custom robot controls such as joysticks,
controller assignment, and live connection state.

### 2026-05-25: Build And Distribution Scope

Decision: Target local builds for the maintainer's Android phone and PC first.
Do not plan public binary publishing yet.

Reasoning: Public binaries means downloadable APKs, Linux packages, app-store
builds, Steam publishing, or similar release artifacts for other users. That is
not needed for the current goal. Local install and run instructions are enough
until the app works reliably on the maintainer's hardware.

### 2026-05-25: Dual Hardware Smoke Test

Decision: The initial smoke-test milestone is confirmed on real hardware.

Result: Android scanned, connected, and changed the robot eyes to blue. The
desktop CLI scanned with BlueZ, found `KRB0002`, connected, wrote blue, red, and
purple eye-color commands, then stopped and disconnected cleanly.

### 2026-05-25: Multi-Robot Rainbow Test

Result: Desktop BlueZ scan found six Kamigami-like robots. Four connected and
accepted rotating rainbow eye-color writes every two seconds for six cycles,
then stopped and disconnected cleanly. Two discovered BlueZ objects failed all
connect attempts because the `org.bluez.Device1.Connect` method was no longer
available on those object paths by connection time.

Follow-up: Improve stale-device handling by refreshing BlueZ managed objects
before each connect attempt and by reporting unavailable devices separately from
real GATT connection failures.

Update: With one robot out of power, the strict five-robot run connected all
five powered robots and ran 21 ticks: 7 rainbow colors times 3 repeats. Every
tick wrote successfully to all five robots, then the test sent stop and
disconnected cleanly.

Update: The final flash sequence was added to the shared light-show path and
confirmed on the same five powered robots. The run flashed white/off five times
at one-second intervals and did not need the red fallback.

### 2026-05-25: Visual Programming Scope

Decision: Visual programming, block editors, rule editors, and saved behavior
programs are out of scope.

Reasoning: The current goal is to revive useful control of existing robots, not
to recreate the original app's full educational programming surface. Keeping the
scope to controls makes the first Android and desktop releases smaller, easier
to test, and more likely to work reliably with real hardware.
