package openkamigami.control

import kotlin.math.abs
import kotlin.math.max
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.MotorPower

data class DriveInput(
    val forward: Float,
    val turn: Float,
)

object DriveMapper {
    fun arcade(
        input: DriveInput,
        deadZone: Float = 0.12f,
        sensitivity: Float = 1f,
    ): MotorPower {
        val forward = input.forward.applyDeadZone(deadZone) * sensitivity
        val turn = input.turn.applyDeadZone(deadZone) * sensitivity
        val rawLeft = forward + turn
        val rawRight = forward - turn
        val scale = max(1f, max(abs(rawLeft), abs(rawRight)))
        return MotorPower(
            left = (rawLeft / scale).coerceIn(-1f, 1f),
            right = (rawRight / scale).coerceIn(-1f, 1f),
        )
    }

    fun isNeutral(input: DriveInput, deadZone: Float = 0.12f): Boolean =
        abs(input.forward) <= deadZone && abs(input.turn) <= deadZone

    private fun Float.applyDeadZone(deadZone: Float): Float {
        val clampedDeadZone = deadZone.coerceIn(0f, 0.95f)
        if (abs(this) <= clampedDeadZone) return 0f
        val scaled = (abs(this) - clampedDeadZone) / (1f - clampedDeadZone)
        return if (this < 0f) -scaled else scaled
    }
}

class DriveCommandLimiter(
    private val minIntervalMs: Long = 80,
    private val changeThreshold: Float = 0.03f,
    private val deadZone: Float = 0.12f,
) {
    private var lastSentAtMs = Long.MIN_VALUE
    private var lastPower: MotorPower? = null
    private var stopped = true

    fun nextPacket(input: DriveInput, nowMs: Long): ByteArray? {
        if (lastSentAtMs != Long.MIN_VALUE && nowMs - lastSentAtMs < minIntervalMs) return null

        if (DriveMapper.isNeutral(input, deadZone)) {
            if (stopped) return null
            stopped = true
            lastPower = MotorPower(0f, 0f)
            lastSentAtMs = nowMs
            return KamigamiProtocol.stopDrive()
        }

        val power = DriveMapper.arcade(input, deadZone)
        val previous = lastPower
        if (previous != null &&
            abs(previous.left - power.left) < changeThreshold &&
            abs(previous.right - power.right) < changeThreshold
        ) {
            return null
        }

        stopped = false
        lastPower = power
        lastSentAtMs = nowMs
        return KamigamiProtocol.directDrive(power)
    }

    fun forceStopPacket(nowMs: Long): ByteArray {
        stopped = true
        lastPower = MotorPower(0f, 0f)
        lastSentAtMs = nowMs
        return KamigamiProtocol.stopDrive()
    }
}
