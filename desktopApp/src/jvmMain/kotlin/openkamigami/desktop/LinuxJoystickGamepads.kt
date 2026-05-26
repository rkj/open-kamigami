package openkamigami.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import openkamigami.control.DriveInput
import openkamigami.transport.ControllerId

data class GamepadDevice(
    val id: ControllerId,
    val path: String,
    val name: String,
)

data class GamepadDriveState(
    val device: GamepadDevice,
    val input: DriveInput,
)

object LinuxJoystickGamepads {
    fun discover(): List<GamepadDevice> =
        File("/dev/input")
            .listFiles { file -> file.name.matches(Regex("js\\d+")) }
            .orEmpty()
            .sortedBy { it.name }
            .map { file ->
                GamepadDevice(
                    id = ControllerId(file.absolutePath),
                    path = file.absolutePath,
                    name = joystickName(file.name) ?: file.name,
                )
            }

    suspend fun read(
        device: GamepadDevice,
        onState: suspend (GamepadDriveState) -> Unit,
    ) {
        withContext(Dispatchers.IO) {
            RandomAccessFile(device.path, "r").use { input ->
                val buffer = ByteArray(8)
                var turn = 0f
                var forward = 0f
                while (currentCoroutineContext().isActive) {
                    input.readFully(buffer)
                    val event = JoystickEvent.decode(buffer)
                    if (event.type and JS_EVENT_AXIS != 0) {
                        when (event.number.toInt()) {
                            AXIS_LEFT_X -> turn = event.value.toAxisFloat()
                            AXIS_LEFT_Y -> forward = -event.value.toAxisFloat()
                        }
                        onState(GamepadDriveState(device, DriveInput(forward = forward, turn = turn)))
                    }
                }
            }
        }
    }

    private fun joystickName(fileName: String): String? =
        runCatching {
            File("/sys/class/input/$fileName/device/name")
                .takeIf { it.exists() }
                ?.readText()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()

    private fun Short.toAxisFloat(): Float =
        (toInt() / 32767f).coerceIn(-1f, 1f)

    private data class JoystickEvent(
        val value: Short,
        val type: Int,
        val number: UByte,
    ) {
        companion object {
            fun decode(bytes: ByteArray): JoystickEvent {
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                buffer.int
                val value = buffer.short
                val type = buffer.get().toInt() and 0xFF
                val number = buffer.get().toUByte()
                return JoystickEvent(value, type, number)
            }
        }
    }

    private const val JS_EVENT_AXIS = 0x02
    private const val AXIS_LEFT_X = 0
    private const val AXIS_LEFT_Y = 1
}
