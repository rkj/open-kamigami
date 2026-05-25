package openkamigami.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals

class KamigamiProtocolTest {
    @Test
    fun encodesEyeColor() {
        assertContentEquals(
            byteArrayOf(0x01, 0x00, 0x10, 0x20, 0x30, 0x00, 0x00),
            KamigamiProtocol.eyeColor(EyeColor(0x10, 0x20, 0x30)),
        )
    }

    @Test
    fun encodesStopDrive() {
        assertContentEquals(
            byteArrayOf(0x02, 0x00, 0x00, 0x00, 0x00, 0x00),
            KamigamiProtocol.stopDrive(),
        )
    }

    @Test
    fun encodesDirectDriveWithClamping() {
        assertContentEquals(
            byteArrayOf(0x02, 0x00, 63, (-63).toByte(), 0x00, 0x00),
            KamigamiProtocol.directDrive(MotorPower(2f, -2f)),
        )
    }
}
