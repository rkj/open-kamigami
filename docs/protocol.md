# Kamigami BLE Protocol

These notes describe the BLE interface used by Kamigami-compatible robots. They are intended to support independently written controller software.

## Discovery

The original controller scans for BLE advertisements and filters for manufacturer-specific advertisement data with company id:

```text
C002
```

## GATT Services

| Purpose | UUID |
| --- | --- |
| Robot control service | `708A96F0-F200-4E2F-96F0-9BC43C3A31C8` |
| Battery service | `0000180F-0000-1000-8000-00805F9B34FB` |
| Device information service | `0000180A-0000-1000-8000-00805F9B34FB` |

## GATT Characteristics

| Purpose | UUID |
| --- | --- |
| Robot command write | `708A96F1-F200-4E2F-96F0-9BC43C3A31C8` |
| Robot notification | `708A96F2-F200-4E2F-96F0-9BC43C3A31C8` |
| Battery level | `00002A19-0000-1000-8000-00805F9B34FB` |
| Firmware revision | `00002A26-0000-1000-8000-00805F9B34FB` |

## Descriptors

| Purpose | UUID |
| --- | --- |
| Client Characteristic Configuration Descriptor | `00002902-0000-1000-8000-00805f9b34fb` |

Enable notifications on the robot notification characteristic, and optionally on the battery level characteristic.

## Command Opcodes

| Command | Opcode |
| --- | --- |
| Power down | `0x00` |
| Eye color | `0x01` |
| Direct motor drive | `0x02` |
| Infrared | `0x03` |
| Update command count | `0x0e` |
| Unified | `0x0f` |
| Motor stabilization config | `0x11` |
| Read response request | `0x20` |
| Configure update frequency | `0x21` |
| Configure IMU | `0x40` |
| Configure IMU2 | `0x41` |
| Update robot UUID/USN | `0x44` |

## Read Response Types

| Response | Code |
| --- | --- |
| LED | `0x01` |
| Motor | `0x02` |
| Infrared | `0x03` |
| IMU | `0x05` |
| IMU2 | `0x06` |
| Data | `0x07` |
| Command count | `0x0c` |
| Command notify | `0x0d` |
| Stabilization config | `0x0f` |
| IMU config | `0x40` |
| IMU2 config | `0x41` |

## Payloads

All payloads are byte arrays written to the robot command write characteristic.

### Power Down

```text
[0x00]
```

### Eye Color

```text
[0x01, 0x00, red, green, blue, 0x00, 0x00]
```

`red`, `green`, and `blue` are raw byte intensity values.

### Direct Drive

```text
[0x02, 0x00, left, right, 0x00, 0x00]
```

The original app scales normalized motor inputs by `63`:

```text
left_byte = int(left_normalized * 63)
right_byte = int(right_normalized * 63)
```

Signed byte behavior is expected for reverse motion.

### Stabilized Drive

```text
[0x02, 0x01, left, right, yaw_low, yaw_high]
```

`yaw_low` and `yaw_high` are the low and high bytes of a 16-bit reference yaw value.

### Stop Drive

```text
[0x02, 0x00, 0x00, 0x00, 0x00, 0x00]
```

### Infrared

```text
[0x03, id, command]
```

`id` is a caller-chosen packet id used to ignore duplicate IR receives. The
original app sent each IR action twice with the same id.

Known battle commands:

| Command | Meaning |
| --- | --- |
| `0x03` | Attack shot |

The original app also used command `0x01` for a heal action, but Open Kamigami
does not expose healing yet.

Incoming IR notifications are emitted on the robot notification characteristic:

```text
[0x03, direction, id, command]
```

Known directions:

| Direction | Meaning |
| --- | --- |
| `0x01` | Front receiver |
| `0x02` | Back receiver |
| `0xff` / `-1` | Any receiver |

### Request IMU Configuration

```text
[0x20, 0x40]
```

### Request IMU2 Configuration

```text
[0x20, 0x41]
```

### Configure Update Frequency

```text
[0x21, imu_frequency, motor_frequency]
```

### Configure IMU

```text
[0x40, acceleration_scale, rotation_scale, filtered]
```

`filtered` is `0x01` when enabled, otherwise `0x00`.

### Configure IMU2

```text
[0x41, ...17_config_bytes]
```

The original app sends an 18-byte packet: opcode `0x41` plus a 17-byte IMU2 configuration buffer.

### Update Robot UUID/USN

```text
[0x44, ...uuid_bytes]
```

The original app converts a hex string to bytes and appends it after opcode `0x44`.

### Update Command Count

```text
[0x0e, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]
```

## Connection Flow

1. Scan for BLE advertisements.
2. Filter for manufacturer-specific company id `C002`.
3. Connect to the discovered BLE peripheral.
4. Discover services.
5. Verify that robot control service `708A96F0-F200-4E2F-96F0-9BC43C3A31C8` exists.
6. Enable notifications on `708A96F2-F200-4E2F-96F0-9BC43C3A31C8`.
7. Write command payloads to `708A96F1-F200-4E2F-96F0-9BC43C3A31C8`.

## Implementation Notes

- Queue GATT operations. Android BLE stacks can behave poorly if reads, writes, and descriptor writes overlap.
- Send stop-drive packets when controller input is released or the app loses focus.
- Treat disconnects and GATT status `133` as recoverable connection failures.
- Keep drive packets rate-limited. The original app used a short timeout around drive writes.
