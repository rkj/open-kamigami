package openkamigami.control

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.MotorPower

class DriveControlTest {
    @Test
    fun quickReleaseStopsImmediatelyDespiteWriteRateLimit() {
        val limiter = DriveCommandLimiter(minIntervalMs = 80)
        limiter.nextPacket(DriveInput(1f, 0f), nowMs = 0)

        assertContentEquals(
            KamigamiProtocol.stopDrive(),
            limiter.nextPacket(DriveInput(0f, 0f), nowMs = 1),
        )
        assertNull(limiter.nextPacket(DriveInput(0f, 0f), nowMs = 2))
        assertNull(limiter.nextPacket(DriveInput(1f, 0f), nowMs = 3))
    }

    @Test
    fun mapsArcadeForwardToBothMotors() {
        val power = DriveMapper.arcade(DriveInput(forward = 1f, turn = 0f), deadZone = 0f)

        assertEquals(1f, power.left)
        assertEquals(1f, power.right)
    }

    @Test
    fun mapsArcadeTurnToOppositeMotors() {
        val power = DriveMapper.arcade(DriveInput(forward = 0f, turn = 1f), deadZone = 0f)

        assertEquals(1f, power.left)
        assertEquals(-1f, power.right)
    }

    @Test
    fun limiterSendsStopOnceOnNeutralRelease() {
        val limiter = DriveCommandLimiter(minIntervalMs = 0, deadZone = 0.1f)

        assertContentEquals(
            KamigamiProtocol.directDrive(MotorPower(1f, 1f)),
            limiter.nextPacket(DriveInput(forward = 1f, turn = 0f), nowMs = 0),
        )
        assertContentEquals(
            KamigamiProtocol.stopDrive(),
            limiter.nextPacket(DriveInput(forward = 0f, turn = 0f), nowMs = 1),
        )
        assertNull(limiter.nextPacket(DriveInput(forward = 0f, turn = 0f), nowMs = 2))
    }
}
