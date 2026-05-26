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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import java.io.File
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import openkamigami.control.DriveCommandLimiter
import openkamigami.control.DriveInput
import openkamigami.protocol.EyeColor
import openkamigami.protocol.KamigamiProtocol
import openkamigami.session.LightShowSession
import openkamigami.session.RobotHandle
import openkamigami.transport.BluezRobotTransport
import openkamigami.transport.ControllerId
import openkamigami.transport.RobotAdvertisement
import openkamigami.transport.RobotEvent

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
    val gamepads = remember { mutableStateListOf<GamepadDevice>() }
    val gamepadInputs = remember { mutableStateMapOf<String, DriveInput>() }
    val gamepadStates = remember { mutableStateMapOf<String, GamepadDriveState>() }
    val assignments = remember { mutableStateMapOf<String, String>() }
    val driveLimiters = remember { mutableMapOf<String, DriveCommandLimiter>() }
    val shieldedRobots = remember { mutableStateMapOf<String, Boolean>() }
    val lastAttackPressedByRobot = remember { mutableMapOf<String, Boolean>() }
    val lastAttackAtByRobot = remember { mutableMapOf<String, Long>() }
    var nextInfraredId by remember { mutableStateOf(1) }
    val logs = remember { mutableStateListOf("Open Kamigami desktop control") }
    val assignmentStore = remember { ControllerAssignmentStore() }
    val controllerBackend = remember { createDesktopControllerBackend { logs += it } }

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
                eventJob = robot.eventJob,
            )
        }

    fun setController(robotId: String, controllerId: String?) {
        if (controllerId == null) {
            assignments.remove(robotId)
            assignmentStore.clear(robotId)
            driveLimiters[robotId]?.forceStopPacket(System.currentTimeMillis())
        } else {
            assignments[robotId] = controllerId
            assignmentStore.save(robotId, controllerId)
        }
    }

    fun autoAssignController(robotId: String) {
        if (assignments.containsKey(robotId)) return
        val storedController = assignmentStore.load(robotId)
            ?.let { controllerId -> gamepads.firstOrNull { it.id.value == controllerId } }
        if (storedController != null) {
            assignments[robotId] = storedController.id.value
            logs += "Restored ${storedController.name} for ${robotId.substringAfterLast('_')}"
            return
        }
        val assignedControllerIds = assignments.values.toSet()
        val controller = gamepads.firstOrNull { it.id.value !in assignedControllerIds } ?: return
        assignments[robotId] = controller.id.value
        assignmentStore.save(robotId, controller.id.value)
        logs += "Assigned ${controller.name} to ${robotId.substringAfterLast('_')}"
    }

    fun handleInfraredHit(robotId: String, label: String, event: RobotEvent.InfraredReceived) {
        val infrared = event.infrared
        if (infrared.command != ATTACK_IR_COMMAND) return

        val direction = infrared.direction.toInfraredDirectionLabel()
        if (shieldedRobots[robotId] == true) {
            logs += "Shield blocked hit on $label from $direction"
            return
        }

        val controllerId = assignments[robotId]
        if (controllerId == null) {
            logs += "Hit $label from $direction; no controller assigned for rumble"
            return
        }

        scope.launch {
            val rumbled = withContext(Dispatchers.IO) {
                controllerBackend.rumble(ControllerId(controllerId), strongMagnitude = 1f, weakMagnitude = 0.85f, durationMs = 350)
            }
            logs += "Hit $label from $direction${if (rumbled) "" else "; rumble unavailable"}"
        }
    }

    fun startRobotEventCollection(id: String, label: String, transport: BluezRobotTransport): Job =
        scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is RobotEvent.InfraredReceived -> handleInfraredHit(id, label, event)
                    is RobotEvent.Failure -> logs += "$label failure: ${event.message}"
                    is RobotEvent.Log -> logs += "$label ${event.message}"
                    else -> Unit
                }
            }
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
                val eventJob = startRobotEventCollection(id, robot.advertisement.shortLabel(), transport)
                updateRobot(id) {
                    it.copy(
                        connected = true,
                        connecting = false,
                        batteryPercent = battery,
                        transport = transport,
                        eventJob = eventJob,
                    )
                }
                autoAssignController(id)
            } else {
                withContext(Dispatchers.IO) { runCatching { transport.disconnect() } }
                updateRobot(id) { it.copy(connecting = false, transport = null) }
            }
            logs += result.message
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val discovered = controllerBackend.discover()
            gamepads.clear()
            gamepads += discovered

            val activeIds = discovered.map { it.id.value }.toSet()
            gamepadInputs.keys.filter { it !in activeIds }.forEach { id ->
                gamepadInputs.remove(id)
                gamepadStates.remove(id)
                assignments.keys.filter { assignments[it] == id }.forEach { assignments.remove(it) }
            }
            delay(2_000)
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
            val now = System.currentTimeMillis()
            val controllerStates = controllerBackend.poll()
            controllerStates.forEach { state ->
                gamepadInputs[state.device.id.value] = state.input
                gamepadStates[state.device.id.value] = state
            }
            val assignmentSnapshot = assignments.toMap()
            val inputSnapshot = gamepadInputs.toMap()
            val controllerStateSnapshot = gamepadStates.toMap()
            val writes = connectedRobots().mapNotNull { robot ->
                val assignedController = assignmentSnapshot[robot.id]
                val input = assignedController?.let { inputSnapshot[it] } ?: DriveInput(0f, 0f)
                val packet = driveLimiters.getOrPut(robot.id) { DriveCommandLimiter() }.nextPacket(input, now)
                packet?.let { robot to it }
            }
            val attackWrites = mutableListOf<Pair<ConnectedDesktopRobot, ByteArray>>()
            connectedRobots().forEach { robot ->
                val state = assignmentSnapshot[robot.id]?.let { controllerStateSnapshot[it] }
                shieldedRobots[robot.id] = state?.shieldPressed == true

                val attackPressed = state?.attackPressed == true
                val wasAttackPressed = lastAttackPressedByRobot[robot.id] == true
                val lastAttackAt = lastAttackAtByRobot[robot.id] ?: 0L
                val cooldownReady = now - lastAttackAt >= ATTACK_COOLDOWN_MS
                if (attackPressed && (!wasAttackPressed || cooldownReady)) {
                    val packet = KamigamiProtocol.infrared(nextInfraredId, ATTACK_IR_COMMAND)
                    nextInfraredId = if (nextInfraredId >= 255) 1 else nextInfraredId + 1
                    lastAttackAtByRobot[robot.id] = now
                    attackWrites += robot to packet
                }
                lastAttackPressedByRobot[robot.id] = attackPressed
            }
            if (writes.isNotEmpty()) {
                val results = withContext(Dispatchers.IO) {
                    writes.map { (robot, packet) ->
                        async {
                            robot.label to runCatching { robot.transport.writeCommand(packet) }
                        }
                    }.awaitAll()
                }
                results.forEach { (label, result) ->
                    result.onFailure { error -> logs += "Drive failed for $label: ${error.message}" }
                }
            }
            if (attackWrites.isNotEmpty()) {
                val results = withContext(Dispatchers.IO) {
                    attackWrites.map { (robot, packet) ->
                        async {
                            robot.label to runCatching {
                                repeat(2) { repeatIndex ->
                                    robot.transport.writeCommand(packet)
                                    if (repeatIndex == 0) delay(40)
                                }
                            }
                        }
                    }.awaitAll()
                }
                results.forEach { (label, result) ->
                    if (result.isSuccess) {
                        logs += "Attack sent from $label"
                    } else {
                        logs += "Attack failed for $label: ${result.exceptionOrNull()?.message}"
                    }
                }
            }
            delay(40)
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
                            robot.eventJob?.cancel()
                            stopRobot(robot.transport)
                            runCatching { robot.transport.disconnect() }
                        }
                    }.awaitAll()
                    runCatching { scanner.disconnect() }
                }
            }
            controllerBackend.close()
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
                                val eventJob = startRobotEventCollection(
                                    id = id,
                                    label = connectedResult.robot.advertisement.shortLabel(),
                                    transport = connectedResult.transport,
                                )
                                updateRobot(id) {
                                    it.copy(
                                        connected = true,
                                        connecting = false,
                                        batteryPercent = connectedResult.batteryPercent,
                                        transport = connectedResult.transport,
                                        eventJob = eventJob,
                                    )
                                }
                                autoAssignController(id)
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
                                    robot.eventJob?.cancel()
                                    stopRobot(robot.transport)
                                    robot.label to runCatching { robot.transport.disconnect() }
                                }
                            }.awaitAll()
                        }
                        connected.forEach { robot ->
                            updateRobot(robot.id) {
                                it.copy(connected = false, connecting = false, batteryPercent = null, transport = null, eventJob = null)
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
            Text("Controllers")
            if (gamepads.isEmpty()) {
                Text("No SDL controllers found")
            } else {
                gamepads.forEach { controller ->
                    val input = gamepadInputs[controller.id.value] ?: DriveInput(0f, 0f)
                    val state = gamepadStates[controller.id.value]
                    Text(
                        "${controller.name} (${controller.backend}) " +
                            "forward=${input.forward.format2()} turn=${input.turn.format2()} " +
                            "attack=${state?.attackPressed == true} shield=${state?.shieldPressed == true}",
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Robots scanning in background")
            robots.forEachIndexed { index, robot ->
                val robotId = robot.advertisement.id.value
                RobotRow(
                    index = index,
                    robot = robot,
                    controllers = gamepads.toList(),
                    selectedControllerId = assignments[robotId],
                    onConnect = { connectRobot(robot) },
                    onDisconnect = {
                        val id = robotId
                        val transport = robot.transport
                        val eventJob = robot.eventJob
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                if (transport != null) {
                                    eventJob?.cancel()
                                    stopRobot(transport)
                                    runCatching { transport.disconnect() }
                                } else {
                                    Result.success(Unit)
                                }
                            }
                            updateRobot(id) {
                                it.copy(connected = false, connecting = false, batteryPercent = null, transport = null, eventJob = null)
                            }
                            logs += if (result.isSuccess) {
                                "Disconnected ${robot.advertisement.shortLabel()}"
                            } else {
                                "Disconnect failed for ${robot.advertisement.shortLabel()}: ${result.exceptionOrNull()?.message}"
                            }
                        }
                    },
                    onControllerSelected = { controllerId -> setController(robotId, controllerId) },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RobotRow(
    index: Int,
    robot: DesktopRobot,
    controllers: List<GamepadDevice>,
    selectedControllerId: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onControllerSelected: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = selectedControllerId
        ?.let { id -> controllers.find { it.id.value == id }?.name ?: id.substringAfterLast('/') }
        ?: "Unassigned"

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
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { if (robot.connected) expanded = it },
        ) {
            OutlinedTextField(
                value = selectedLabel,
                onValueChange = {},
                readOnly = true,
                enabled = robot.connected,
                label = { Text("Controller") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = robot.connected)
                    .fillMaxWidth(0.28f),
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Unassigned") },
                    onClick = {
                        onControllerSelected(null)
                        expanded = false
                    },
                )
                controllers.forEach { controller ->
                    DropdownMenuItem(
                        text = { Text("${controller.name} (${controller.backend})") },
                        onClick = {
                            onControllerSelected(controller.id.value)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

private data class DesktopRobot(
    val advertisement: RobotAdvertisement,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val batteryPercent: Int? = null,
    val transport: BluezRobotTransport? = null,
    val eventJob: Job? = null,
)

private data class ConnectedDesktopRobot(
    val id: String,
    val label: String,
    val transport: BluezRobotTransport,
    val eventJob: Job?,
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

private class ControllerAssignmentStore {
    private val file = File(
        System.getProperty("user.home"),
        ".config/open-kamigami/controller-assignments.properties",
    )

    fun load(robotId: String): String? =
        properties().getProperty(robotId)

    fun save(robotId: String, controllerId: String) {
        val properties = properties()
        properties.setProperty(robotId, controllerId)
        store(properties)
    }

    fun clear(robotId: String) {
        val properties = properties()
        properties.remove(robotId)
        store(properties)
    }

    private fun properties(): Properties {
        val properties = Properties()
        if (file.exists()) {
            file.inputStream().use(properties::load)
        }
        return properties
    }

    private fun store(properties: Properties) {
        file.parentFile.mkdirs()
        file.outputStream().use { output ->
            properties.store(output, "Open Kamigami controller assignments")
        }
    }
}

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

internal fun Float.format2(): String =
    "%+.2f".format(this)

private fun Int.toInfraredDirectionLabel(): String =
    when (this) {
        1 -> "front"
        2 -> "back"
        -1 -> "any"
        else -> "direction $this"
    }

private const val ATTACK_IR_COMMAND = 3
private const val ATTACK_COOLDOWN_MS = 500L
