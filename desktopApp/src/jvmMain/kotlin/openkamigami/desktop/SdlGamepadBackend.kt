package openkamigami.desktop

import com.studiohartman.jamepad.ControllerAxis
import com.studiohartman.jamepad.ControllerIndex
import com.studiohartman.jamepad.ControllerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import openkamigami.control.DriveInput
import openkamigami.transport.ControllerId

class SdlGamepadBackend : DesktopControllerBackend {
    override val name: String = "SDL GameController"
    private val manager = ControllerManager()

    init {
        manager.initSDLGamepad()
    }

    override suspend fun discover(): List<GamepadDevice> =
        withContext(Dispatchers.IO) {
            manager.update()
            controllers().map { controller ->
                controller.toDevice()
            }
        }

    override suspend fun poll(): List<GamepadDriveState> =
        withContext(Dispatchers.IO) {
            manager.update()
            controllers().map { controller ->
                GamepadDriveState(
                    device = controller.toDevice(),
                    input = DriveInput(
                        forward = -controller.getAxisState(ControllerAxis.LEFTY).coerceIn(-1f, 1f),
                        turn = controller.getAxisState(ControllerAxis.LEFTX).coerceIn(-1f, 1f),
                    ),
                )
            }
        }

    override fun close() {
        runCatching { manager.quitSDLGamepad() }
    }

    private fun controllers(): List<ControllerIndex> =
        (0 until manager.numControllers)
            .mapNotNull { index ->
                runCatching { manager.getControllerIndex(index) }
                    .getOrNull()
                    ?.takeIf { it.isConnected }
            }

    private fun ControllerIndex.toDevice(): GamepadDevice {
        val stableId = "sdl:$index"
        return GamepadDevice(
            id = ControllerId(stableId),
            path = stableId,
            name = runCatching { name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Controller $index",
            backend = name,
        )
    }
}
