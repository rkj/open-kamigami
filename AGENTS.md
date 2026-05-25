# Agent Instructions

This repository is for an unofficial, clean-room controller for Kamigami-compatible BLE robots.

## Boundaries

- Do not commit original APKs, rebuilt APKs, firmware bundles, decompiled source, copied proprietary code, original app assets, sounds, videos, logos, or signing keys.
- Do not import files from the APK patcher repo except factual protocol notes that are already documented.
- Product names may be used descriptively for compatibility, but do not present this as an official Mattel, Dash Robotics, or Kamigami project.

## Implementation Guidance

- Keep code independently written.
- Use `docs/protocol.md` as the source of truth for BLE UUIDs, command bytes, and connection flow.
- When implementing robot control, always send a stop-drive packet when input is released, focus is lost, or the connection is closing.
- Queue BLE GATT operations; do not overlap reads, writes, descriptor writes, or notification setup.
- Prefer a small, testable protocol layer before building UI or gamepad features.

## Documentation

- Update protocol docs when behavior is confirmed on real hardware.
- Mark uncertain reverse-engineered behavior clearly as provisional.
- Keep legal/disclaimer language in `LEGAL.md` and `README.md` aligned with the clean-room boundary.
