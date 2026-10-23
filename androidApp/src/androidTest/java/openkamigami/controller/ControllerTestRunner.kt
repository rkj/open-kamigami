package openkamigami.controller

import android.app.Activity
import android.content.Intent
import androidx.test.runner.AndroidJUnitRunner
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import openkamigami.transport.*

/** Replace only the BLE boundary; exercise the real Activity and resources. */
class ControllerTestRunner : AndroidJUnitRunner() {
    override fun newActivity(cl: ClassLoader, className: String, intent: Intent): Activity =
        if (className == MainActivity::class.java.name) FakeControllerActivity()
        else super.newActivity(cl, className, intent)
}

class FakeControllerActivity : MainActivity() {
    override fun createTransport(): RobotTransport = transport
    companion object { var transport = FakeRobotTransport() }
}

class FakeRobotTransport : RobotTransport {
    override val events = MutableSharedFlow<RobotEvent>(extraBufferCapacity = 16)
    val commands = mutableListOf<ByteArray>()
    var disconnected = false
    var scanGate: CompletableDeferred<Unit>? = null
    var failScan = false
    override suspend fun scan() = flow {
        scanGate?.await()
        check(!failScan) { "Test scan failure" }
        emit(RobotAdvertisement(RobotId("test-robot"), "Family robot", -50))
    }
    override suspend fun connect(id: RobotId) { disconnected = false }
    override suspend fun writeCommand(bytes: ByteArray) { commands += bytes }
    override suspend fun disconnect() { disconnected = true }
}
