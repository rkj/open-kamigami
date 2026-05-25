package openkamigami.session

import openkamigami.protocol.EyeColor
import openkamigami.protocol.KamigamiProtocol
import openkamigami.transport.RobotId
import openkamigami.transport.RobotTransport

class SmokeTestSession(
    private val transport: RobotTransport,
) {
    suspend fun connectAndSetEyeColor(robotId: RobotId, color: EyeColor = EyeColor(0, 128, 255)) {
        transport.connect(robotId)
        transport.writeCommand(KamigamiProtocol.eyeColor(color))
    }

    suspend fun stopAndDisconnect() {
        runCatching { transport.writeCommand(KamigamiProtocol.stopDrive()) }
        transport.disconnect()
    }
}
