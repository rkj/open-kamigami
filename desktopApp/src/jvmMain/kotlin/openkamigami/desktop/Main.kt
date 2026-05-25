package openkamigami.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import openkamigami.protocol.EyeColor
import openkamigami.protocol.KamigamiProtocol
import openkamigami.session.LightShowSession
import openkamigami.session.RobotHandle
import openkamigami.transport.BluezRobotTransport
import openkamigami.transport.RobotAdvertisement

fun main() {
    System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "Open Kamigami",
        ) {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DesktopControlScreen()
                }
            }
        }
    }
}

@Composable
private fun DesktopControlScreen() {
    val scope = rememberCoroutineScope()
    val scanner = remember { BluezRobotTransport() }
    val robots = remember { mutableStateListOf<DesktopRobot>() }
    val logs = remember { mutableStateListOf("Open Kamigami desktop control") }

    fun upsertRobot(advertisement: RobotAdvertisement) {
        val index = robots.indexOfFirst { it.advertisement.id == advertisement.id }
        if (index >= 0) {
            robots[index] = robots[index].copy(advertisement = advertisement)
        } else {
            robots += DesktopRobot(advertisement)
        }
    }

    fun updateRobot(id: String, update: (DesktopRobot) -> DesktopRobot) {
        val index = robots.indexOfFirst { it.advertisement.id.value == id }
        if (index >= 0) {
            robots[index] = update(robots[index])
        }
    }

    fun connectedHandles(): List<RobotHandle> =
        robots.mapNotNull { robot ->
            val transport = robot.transport ?: return@mapNotNull null
            RobotHandle(robot.advertisement.id, robot.advertisement.shortLabel(), transport)
        }

    fun connectedRobots(): List<ConnectedDesktopRobot> =
        robots.mapNotNull { robot ->
            val transport = robot.transport ?: return@mapNotNull null
            ConnectedDesktopRobot(
                id = robot.advertisement.id.value,
                label = robot.advertisement.shortLabel(),
                transport = transport,
            )
        }

    fun connectRobot(robot: DesktopRobot) {
        val id = robot.advertisement.id.value
        scope.launch {
            updateRobot(id) { it.copy(connecting = true) }
            val transport = BluezRobotTransport()
            val result = withContext(Dispatchers.IO) {
                connectWithRetries(robot.advertisement, transport, attempts = 5, writeBlue = true)
            }
            if (result.connected) {
                val battery = withContext(Dispatchers.IO) { runCatching { transport.readBatteryLevel() }.getOrNull() }
                updateRobot(id) {
                    it.copy(
                        connected = true,
                        connecting = false,
                        batteryPercent = battery,
                        transport = transport,
                    )
                }
            } else {
                withContext(Dispatchers.IO) { runCatching { transport.disconnect() } }
                updateRobot(id) { it.copy(connecting = false, transport = null) }
            }
            logs += result.message
        }
    }

    LaunchedEffect(Unit) {
        launch(Dispatchers.IO) {
            scanner.scan().collect { advertisement ->
                scope.launch {
                    upsertRobot(advertisement)
                    logs += "Found ${advertisement.label()}"
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            val connected = robots.mapNotNull { robot ->
                val transport = robot.transport ?: return@mapNotNull null
                robot.advertisement.id.value to transport
            }
            connected.forEach { (id, transport) ->
                val battery = withContext(Dispatchers.IO) { runCatching { transport.readBatteryLevel() }.getOrNull() }
                updateRobot(id) { it.copy(batteryPercent = battery) }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val connected = connectedRobots()
            runBlocking {
                withContext(Dispatchers.IO) {
                    connected.map { robot ->
                        async {
                            stopRobot(robot.transport)
                            runCatching { robot.transport.disconnect() }
                        }
                    }.awaitAll()
                    runCatching { scanner.disconnect() }
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = robots.any { !it.connected && !it.connecting },
                onClick = {
                    val pending = robots.filter { !it.connected && !it.connecting }
                    logs += "Connecting ${pending.size} robot(s)"
                    pending.forEach { robot ->
                        updateRobot(robot.advertisement.id.value) { it.copy(connecting = true) }
                    }
                    scope.launch {
                        val results = withContext(Dispatchers.IO) {
                            pending.map { robot ->
                                async {
                                    val transport = BluezRobotTransport()
                                    val result = connectWithRetries(
                                        robot = robot.advertisement,
                                        transport = transport,
                                        attempts = 5,
                                        writeBlue = true,
                                    )
                                    val battery = if (result.connected) {
                                        runCatching { transport.readBatteryLevel() }.getOrNull()
                                    } else {
                                        null
                                    }
                                    DesktopConnectResult(robot, transport, result, battery)
                                }
                            }.awaitAll()
                        }
                        results.forEach { connectedResult ->
                            val id = connectedResult.robot.advertisement.id.value
                            if (connectedResult.result.connected) {
                                updateRobot(id) {
                                    it.copy(
                                        connected = true,
                                        connecting = false,
                                        batteryPercent = connectedResult.batteryPercent,
                                        transport = connectedResult.transport,
                                    )
                                }
                            } else {
                                withContext(Dispatchers.IO) { runCatching { connectedResult.transport.disconnect() } }
                                updateRobot(id) { it.copy(connecting = false, transport = null) }
                            }
                            logs += connectedResult.result.message
                        }
                    }
                },
            ) {
                Text("Connect all")
            }
            Button(
                enabled = connectedHandles().isNotEmpty(),
                onClick = {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                LightShowSession(connectedHandles()) { message -> scope.launch { logs += message } }
                                    .rainbow(repeatsPerColor = 3, periodMs = 2_000, reconnectAttempts = 5)
                            }
                        }.onFailure { logs += "Rainbow failed: ${it.message}" }
                    }
                },
            ) {
                Text("Rainbow connected")
            }
            Button(
                enabled = connectedHandles().isNotEmpty(),
                onClick = {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                LightShowSession(connectedHandles()) { message -> scope.launch { logs += message } }
                                    .flash(flashes = 5, intervalMs = 1_000, reconnectAttempts = 5)
                            }
                        }.onFailure { logs += "Flash failed: ${it.message}" }
                    }
                },
            ) {
                Text("Flash connected")
            }
            Button(
                enabled = connectedHandles().isNotEmpty(),
                onClick = {
                    scope.launch {
                        val connected = connectedRobots()
                        val results = withContext(Dispatchers.IO) {
                            connected.map { robot ->
                                async {
                                    robot.label to stopRobot(robot.transport)
                                }
                            }.awaitAll()
                        }
                        results.forEach { (label, result) ->
                            logs += if (result.isSuccess) {
                                "Stopped $label"
                            } else {
                                "Stop failed for $label: ${result.exceptionOrNull()?.message}"
                            }
                        }
                    }
                },
            ) {
                Text("Stop all")
            }
            Button(
                enabled = connectedHandles().isNotEmpty(),
                onClick = {
                    scope.launch {
                        val connected = connectedRobots()
                        val results = withContext(Dispatchers.IO) {
                            connected.map { robot ->
                                async {
                                    stopRobot(robot.transport)
                                    robot.label to runCatching { robot.transport.disconnect() }
                                }
                            }.awaitAll()
                        }
                        connected.forEach { robot ->
                            updateRobot(robot.id) {
                                it.copy(connected = false, connecting = false, batteryPercent = null, transport = null)
                            }
                        }
                        results.forEach { (label, result) ->
                            logs += if (result.isSuccess) {
                                "Disconnected $label"
                            } else {
                                "Disconnect failed for $label: ${result.exceptionOrNull()?.message}"
                            }
                        }
                    }
                },
            ) {
                Text("Disconnect all")
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Robots scanning in background")
            robots.forEachIndexed { index, robot ->
                RobotRow(
                    index = index,
                    robot = robot,
                    onConnect = { connectRobot(robot) },
                    onDisconnect = {
                        val id = robot.advertisement.id.value
                        val transport = robot.transport
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                if (transport != null) {
                                    stopRobot(transport)
                                    runCatching { transport.disconnect() }
                                } else {
                                    Result.success(Unit)
                                }
                            }
                            updateRobot(id) {
                                it.copy(connected = false, connecting = false, batteryPercent = null, transport = null)
                            }
                            logs += if (result.isSuccess) {
                                "Disconnected ${robot.advertisement.shortLabel()}"
                            } else {
                                "Disconnect failed for ${robot.advertisement.shortLabel()}: ${result.exceptionOrNull()?.message}"
                            }
                        }
                    },
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            logs.takeLast(200).forEach { Text(it) }
        }
    }
}

@Composable
private fun RobotRow(
    index: Int,
    robot: DesktopRobot,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "$index ${robot.advertisement.name ?: "robot"} RSSI=${robot.advertisement.rssi ?: "?"} " +
                "battery=${robot.batteryPercent?.let { "$it%" } ?: "?"} " +
                when {
                    robot.connecting -> "connecting"
                    robot.connected -> "connected"
                    else -> "discovered"
                },
        )
        Button(enabled = !robot.connected && !robot.connecting, onClick = onConnect) {
            Text("Connect")
        }
        Button(enabled = robot.connected, onClick = onDisconnect) {
            Text("Disconnect")
        }
    }
}

private data class DesktopRobot(
    val advertisement: RobotAdvertisement,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val batteryPercent: Int? = null,
    val transport: BluezRobotTransport? = null,
)

private data class ConnectedDesktopRobot(
    val id: String,
    val label: String,
    val transport: BluezRobotTransport,
)

private data class DesktopConnectResult(
    val robot: DesktopRobot,
    val transport: BluezRobotTransport,
    val result: ConnectAttemptResult,
    val batteryPercent: Int?,
)

private data class ConnectAttemptResult(
    val connected: Boolean,
    val message: String,
)

private suspend fun connectWithRetries(
    robot: RobotAdvertisement,
    transport: BluezRobotTransport,
    attempts: Int,
    writeBlue: Boolean,
): ConnectAttemptResult {
    val messages = mutableListOf<String>()
    repeat(attempts) { attemptIndex ->
        val attempt = attemptIndex + 1
        runCatching {
            transport.connect(robot.id)
            if (writeBlue) {
                transport.writeCommand(KamigamiProtocol.eyeColor(EyeColor(0, 128, 255)))
            }
        }.onSuccess {
            return ConnectAttemptResult(
                connected = true,
                message = "Connected ${robot.shortLabel()} on attempt $attempt",
            )
        }.onFailure { error ->
            messages += "${robot.shortLabel()} attempt $attempt failed: ${error.message}"
            runCatching { transport.disconnect() }
            delay(1_000)
        }
    }
    return ConnectAttemptResult(
        connected = false,
        message = "Failed ${robot.shortLabel()} after $attempts attempts. ${messages.joinToString(" | ")}",
    )
}

private suspend fun stopRobot(transport: BluezRobotTransport): Result<Unit> =
    runCatching {
        repeat(3) { attempt ->
            transport.writeCommand(KamigamiProtocol.stopDrive())
            if (attempt < 2) {
                delay(100)
            }
        }
    }

private fun RobotAdvertisement.label(): String =
    "${name ?: "robot"} ${id.value} RSSI=${rssi ?: "?"}"

private fun RobotAdvertisement.shortLabel(): String =
    "${name ?: "robot"}:${id.value.substringAfterLast('_')}"
