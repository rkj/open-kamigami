package openkamigami.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import openkamigami.transport.RobotAdvertisement
import openkamigami.transport.RobotEvent
import openkamigami.transport.RobotId
import openkamigami.transport.RobotTransport

class LightShowSessionTest {
    @Test
    fun cancelledRainbowDoesNotReconnectAfterAppPauses() = runBlocking {
        val transport = CancelledTransport()
        val session = LightShowSession(listOf(RobotHandle(RobotId("test"), "Test robot", transport)))

        assertFailsWith<CancellationException> { session.rainbow(reconnectAttempts = 1) }

        assertEquals(0, transport.connects)
        assertEquals(0, transport.disconnects)
    }

    @Test
    fun cancelledFlashDoesNotReconnectOrWriteFallback() = runBlocking {
        val transport = CancelledTransport()
        val session = LightShowSession(listOf(RobotHandle(RobotId("test"), "Test robot", transport)))

        assertFailsWith<CancellationException> { session.flash(reconnectAttempts = 1) }

        assertEquals(1, transport.writes)
        assertEquals(0, transport.connects)
        assertEquals(0, transport.disconnects)
    }

    private class CancelledTransport : RobotTransport {
        override val events = emptyFlow<RobotEvent>()
        var connects = 0
        var disconnects = 0
        var writes = 0

        override suspend fun scan() = emptyFlow<RobotAdvertisement>()
        override suspend fun connect(id: RobotId) { connects++ }
        override suspend fun disconnect() { disconnects++ }
        override suspend fun writeCommand(bytes: ByteArray) {
            writes++
            throw CancellationException("App paused")
        }
    }
}
