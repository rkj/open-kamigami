package openkamigami.protocol

import kotlin.math.roundToInt

object KamigamiUuids {
    const val ROBOT_SERVICE = "708A96F0-F200-4E2F-96F0-9BC43C3A31C8"
    const val COMMAND_WRITE = "708A96F1-F200-4E2F-96F0-9BC43C3A31C8"
    const val NOTIFICATION = "708A96F2-F200-4E2F-96F0-9BC43C3A31C8"
    const val BATTERY_SERVICE = "0000180F-0000-1000-8000-00805F9B34FB"
    const val BATTERY_LEVEL = "00002A19-0000-1000-8000-00805F9B34FB"
    const val DEVICE_INFO_SERVICE = "0000180A-0000-1000-8000-00805F9B34FB"
    const val FIRMWARE_REVISION = "00002A26-0000-1000-8000-00805F9B34FB"
    const val CCCD = "00002902-0000-1000-8000-00805F9B34FB"
}

object KamigamiAdvertisement {
    const val MANUFACTURER_ID = 0xC002
}

data class EyeColor(val red: Int, val green: Int, val blue: Int) {
    init {
        require(red in 0..255) { "red must be 0..255" }
        require(green in 0..255) { "green must be 0..255" }
        require(blue in 0..255) { "blue must be 0..255" }
    }
}

data class MotorPower(val left: Float, val right: Float)

data class InfraredMessage(
    val direction: Int,
    val id: Int,
    val command: Int,
)

object KamigamiProtocol {
    fun eyeColor(color: EyeColor): ByteArray =
        byteArrayOf(0x01, 0x00, color.red.toByte(), color.green.toByte(), color.blue.toByte(), 0x00, 0x00)

    fun stopDrive(): ByteArray = byteArrayOf(0x02, 0x00, 0x00, 0x00, 0x00, 0x00)

    fun infrared(id: Int, command: Int): ByteArray =
        byteArrayOf(0x03, id.toByte(), command.toByte())

    fun directDrive(power: MotorPower): ByteArray =
        byteArrayOf(
            0x02,
            0x00,
            power.left.toMotorByte(),
            power.right.toMotorByte(),
            0x00,
            0x00,
        )

    private fun Float.toMotorByte(): Byte {
        val scaled = coerceIn(-1f, 1f) * 63f
        return scaled.roundToInt().toByte()
    }

    fun parseInfraredNotification(bytes: ByteArray): InfraredMessage? {
        if (bytes.size < 4 || bytes[0] != 0x03.toByte()) return null
        return InfraredMessage(
            direction = bytes[1].toInt(),
            id = bytes[2].toInt() and 0xFF,
            command = bytes[3].toInt() and 0xFF,
        )
    }
}
