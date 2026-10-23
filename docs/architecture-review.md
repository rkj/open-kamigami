# Android/Linux architecture review

Reviewed 2026-10-22 against the independently written controller source.

## Recommendation

Keep Kotlin Multiplatform. The existing `shared` module already supplies protocol
encoding, drive mapping, command limiting, light shows, and a transport interface
to both applications. Android uses platform Bluetooth GATT; Linux uses BlueZ
over system D-Bus. This is a suitable architecture for offline family play.
There is no need for a server, account, web runtime, or the discontinued APK.

The Android UI currently uses native Activity/View widgets, while desktop uses
Compose. Shared Compose UI is a proposal, not the current implementation.
Retain the working platform UIs while extracting a shared session state machine
and battle rules; a UI rewrite is not necessary for a first family test.

## What exists

- Android: single robot, touch drive pad, gamepad drive, eye colors/light shows,
  IR shooting and a locally modeled shield/score. Touch Shoot/Shield buttons
  were added during this review.
- Linux: multiple robot transports, controller assignments, gamepad driving,
  battery reads, light shows, local IR battle scoring, and synthetic sound.
- Common tests cover protocol bytes, clamping, arcade mapping, and stop release.
- Android now targets API 37 with minimum API 24. JVM bytecode is now pinned to Java
  17, avoiding accidental dependence on whichever JDK built the desktop app.
- A Debian desktop package and GitHub CI build are configured.

The README records earlier physical BLE smoke tests on both platforms. That is
historical evidence, not validation of changes made in this review.

## Issues addressed in this review

- A quick neutral/release event could be dropped inside the motor-write rate
  limit, leaving the last movement active. Stops now bypass that interval, with
  a regression test.
- Android command writes could overwrite the completion waiter of another
  operation. A transport mutex now serializes connection, writes, and closing;
  notification CCCD completion gates service readiness. Operations have bounded
  waits, invalidate the connection on write failure, and ignore old GATT callbacks.
- Linux command writes, battery reads, and connection/closing operations now
  share a mutex per robot. Separate robots can still operate concurrently.
- Android Activity destruction canceled its own disconnect coroutine. Cleanup
  now runs in a separate bounded-operation scope. Pause cancels pending UI work
  and requests stop; light-show cancellation no longer initiates a reconnect.
- Desktop now requests stop on focus loss and suppresses gamepad movement and
  attack/shield input while unfocused. Clearing a controller assignment no longer
  consumes a stop packet without sending it.
- Android 6–11 needed legacy Bluetooth manifest permissions. Android 12+ now
  declares scan use without location derivation; verify discovery on real robots.
- Scan failures now produce a visible Android message rather than an uncaught
  coroutine error.

## Remaining work before a public release

The current application remains a development controller. Priorities are:

1. Run the physical-device release checks in [release.md](release.md), including
   abrupt controller removal and radio loss. App code cannot guarantee a stop
   when the Bluetooth link is already gone; verify firmware behavior.
2. Replace BlueZ notification-value polling with D-Bus `PropertiesChanged`
   signals. Polling deduplicates identical bytes and can miss rapid IR events.
   Observe device `Connected`/`ServicesResolved` signals so unexpected disconnects
   immediately update desktop state instead of surfacing only on the next write.
3. Move duplicated battle timing/state out of the two large UI files into common
   tested code. Add a real session state model, explicit connection errors, and
   fake-transport tests for shutdown, reconnect, and command failure.
4. Add lifecycle ownership for BlueZ connections and background scopes so removed
   robot sessions close D-Bus resources. Current disconnect stops notifications
   and disconnects the robot but retains the transport's bus connection.
5. Android phone sizing/insets, permission guidance, light/dark styling and a
   fixed Stop control were implemented on 2026-10-23. Multi-robot selection and
   broader accessibility review remain separate work. Desktop currently relies
   on a gamepad for driving; keyboard driving is still a roadmap item.
6. Finish store identity, privacy disclosure, child audience review, screenshots,
   upload signing, and testing-account requirements. Linux needs a clean-machine
   package install test and separate Steam Deck validation; a Debian package
   does not establish SteamOS or ARM64 desktop support.

No firmware changes or proprietary app distribution are needed for this plan.

## Validation from this review

- `:shared:jvmTest`: 11 tests passed, zero failures/errors, including quick-release
  stopping and cancellation without light-show reconnects.
- `:androidApp:assembleDebug`, `:androidApp:lintDebug`, and
  `:androidApp:bundleRelease`: passed. Lint has warnings, including unfinished
  launcher identity and untranslated development UI, but no errors.
- `:desktopApp:jvmJar` and `:desktopApp:createDistributable`: passed on Linux
  x86_64. `scripts/package-linux` created a portable tarball; its launcher and
  bundled runtime are present.
- Android debug APK verification passed with v1/v2 signatures. The release AAB
  was explicitly checked and is unsigned; it cannot yet be uploaded to Play.
- The host used JDK 26; the documented/CI build uses JDK 21 and fixed Java 17
  bytecode targets. CI itself has not been observed running in this session.
- No Android device was attached to ADB. No new physical robot behavior was
  verified. Debian packaging and clean-machine installs remain unverified.
