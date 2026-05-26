package openkamigami.transport

import kotlinx.coroutines.flow.Flow
import openkamigami.protocol.InfraredMessage

@JvmInline
value class RobotId(val value: String)

@JvmInline
value class ControllerId(val value: String)

data class RobotAdvertisement(
    val id: RobotId,
    val name: String?,
    val rssi: Int?,
)

data class ControlAssignment(
    val controllerId: ControllerId,
    val robotId: RobotId,
)

sealed interface RobotEvent {
    data class Log(val message: String) : RobotEvent
    data class Connected(val robotId: RobotId) : RobotEvent
    data class Disconnected(val robotId: RobotId?, val reason: String?) : RobotEvent
    data class ServicesReady(val robotId: RobotId) : RobotEvent
    data class NotificationReceived(val bytes: ByteArray) : RobotEvent {
        override fun equals(other: Any?): Boolean =
            other is NotificationReceived && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class InfraredReceived(val infrared: InfraredMessage) : RobotEvent
    data class CommandWritten(val bytes: ByteArray) : RobotEvent {
        override fun equals(other: Any?): Boolean =
            other is CommandWritten && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class Failure(val message: String, val cause: Throwable? = null) : RobotEvent
}

interface RobotTransport {
    val events: Flow<RobotEvent>

    suspend fun scan(): Flow<RobotAdvertisement>

    suspend fun connect(id: RobotId)

    suspend fun writeCommand(bytes: ByteArray)

    suspend fun disconnect()
}
