package openkamigami.desktop

import openkamigami.control.DriveInput
import openkamigami.transport.ControllerId

data class GamepadDevice(
    val id: ControllerId,
    val path: String,
    val name: String,
    val backend: String,
)

data class GamepadDriveState(
    val device: GamepadDevice,
    val input: DriveInput,
    val attackPressed: Boolean = false,
    val shieldPressed: Boolean = false,
)

interface DesktopControllerBackend : AutoCloseable {
    val name: String

    suspend fun discover(): List<GamepadDevice>

    suspend fun poll(): List<GamepadDriveState>

    fun rumble(controllerId: ControllerId, strongMagnitude: Float = 0.8f, weakMagnitude: Float = 0.8f, durationMs: Int = 250): Boolean =
        false
}

fun createDesktopControllerBackend(log: (String) -> Unit): DesktopControllerBackend =
    runCatching {
        SdlGamepadBackend()
    }.onSuccess {
        log("Controller backend: ${it.name}")
    }.getOrElse { error ->
        log("SDL controller backend unavailable: ${error.message}")
        NoControllerBackend
    }

private object NoControllerBackend : DesktopControllerBackend {
    override val name: String = "No controller backend"

    override suspend fun discover(): List<GamepadDevice> =
        emptyList()

    override suspend fun poll(): List<GamepadDriveState> =
        emptyList()

    override fun close() = Unit
}
