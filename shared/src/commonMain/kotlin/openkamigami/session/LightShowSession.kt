package openkamigami.session

import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import openkamigami.protocol.EyeColor
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.toHexString
import openkamigami.transport.RobotId
import openkamigami.transport.RobotTransport

data class RobotHandle(
    val id: RobotId,
    val label: String,
    val transport: RobotTransport,
)

object LightShowPalette {
    val rainbow: List<EyeColor> = listOf(
        EyeColor(255, 0, 0),
        EyeColor(255, 127, 0),
        EyeColor(255, 255, 0),
        EyeColor(0, 255, 0),
        EyeColor(0, 0, 255),
        EyeColor(75, 0, 130),
        EyeColor(148, 0, 211),
    )
}

class LightShowSession(
    private val robots: List<RobotHandle>,
    private val log: (String) -> Unit = {},
) {
    init {
        require(robots.isNotEmpty()) { "at least one robot is required" }
    }

    suspend fun rainbow(
        repeatsPerColor: Int = 3,
        periodMs: Long = 2_000,
        reconnectAttempts: Int = 0,
    ) {
        require(repeatsPerColor > 0) { "repeatsPerColor must be positive" }
        require(periodMs >= 0) { "periodMs must be non-negative" }

        val palette = LightShowPalette.rainbow
        val cycles = palette.size * repeatsPerColor
        log("Starting rainbow: ${robots.size} robot(s), $cycles ticks")
        repeat(cycles) { tick ->
            robots.forEachIndexed { index, robot ->
                val color = palette[(tick + index) % palette.size]
                writeColorWithReconnect(robot, color, reconnectAttempts, "tick", tick)
            }
            delay(periodMs)
        }
    }

    suspend fun flash(
        flashes: Int = 5,
        intervalMs: Long = 1_000,
        reconnectAttempts: Int = 0,
    ) {
        require(flashes > 0) { "flashes must be positive" }
        require(intervalMs >= 0) { "intervalMs must be non-negative" }

        val white = EyeColor(255, 255, 255)
        val off = EyeColor(0, 0, 0)
        val fallback = EyeColor(255, 0, 0)
        log("Starting flash: $flashes white/off flashes")
        repeat(flashes) { flash ->
            robots.forEach { robot -> writeColorWithReconnect(robot, white, reconnectAttempts, "flash-white", flash) }
            delay(intervalMs)
            robots.forEach { robot ->
                runCatching {
                    writeColorWithReconnect(robot, off, reconnectAttempts, "flash-off", flash)
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    log("flash=$flash ${robot.label} off failed (${error.message}); writing red fallback")
                    writeColorWithReconnect(robot, fallback, reconnectAttempts, "flash-red-fallback", flash)
                }
            }
            delay(intervalMs)
        }
    }

    private suspend fun writeColorWithReconnect(
        robot: RobotHandle,
        color: EyeColor,
        reconnectAttempts: Int,
        label: String,
        tick: Int,
    ) {
        val command = KamigamiProtocol.eyeColor(color)
        repeat(2) { writeAttempt ->
            runCatching {
                robot.transport.writeCommand(command)
            }.onSuccess {
                log("$label=$tick ${robot.label} color=${color.red},${color.green},${color.blue} bytes=${command.toHexString()}")
                return
            }.onFailure { error ->
                if (error is CancellationException) throw error
                log("$label=$tick ${robot.label} write attempt ${writeAttempt + 1} failed: ${error.message}")
                runCatching { robot.transport.disconnect() }
                if (!reconnect(robot, reconnectAttempts)) {
                    error("Could not reconnect ${robot.label} for $label $tick")
                }
            }
        }
        error("Could not write color to ${robot.label} for $label $tick")
    }

    private suspend fun reconnect(robot: RobotHandle, reconnectAttempts: Int): Boolean {
        repeat(reconnectAttempts) { attemptIndex ->
            val attempt = attemptIndex + 1
            runCatching {
                robot.transport.connect(robot.id)
            }.onSuccess {
                log("Connected ${robot.label} on attempt $attempt")
                return true
            }.onFailure { error ->
                if (error is CancellationException) throw error
                log("${robot.label} reconnect attempt $attempt failed: ${error.message}")
                runCatching { robot.transport.disconnect() }
                delay(1_000)
            }
        }
        return false
    }
}
