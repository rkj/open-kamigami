package openkamigami.desktop

import com.googlecode.lanterna.SGR
import com.googlecode.lanterna.TerminalPosition
import com.googlecode.lanterna.TerminalSize
import com.googlecode.lanterna.TextColor
import com.googlecode.lanterna.input.KeyStroke
import com.googlecode.lanterna.input.KeyType
import com.googlecode.lanterna.screen.Screen
import com.googlecode.lanterna.screen.TerminalScreen
import com.googlecode.lanterna.screen.Screen.RefreshType
import com.googlecode.lanterna.terminal.Terminal
import com.googlecode.lanterna.terminal.ansi.ANSITerminal
import java.nio.charset.Charset
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import openkamigami.protocol.EyeColor
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.toHexString
import openkamigami.session.LightShowSession
import openkamigami.session.RobotHandle
import openkamigami.transport.BluezRobotTransport
import openkamigami.transport.RobotAdvertisement

private val commandHelp = listOf(
    "list" to "show robots",
    "connect <n>" to "connect one",
    "connectall [n]" to "connect many",
    "disconnect [n]" to "disconnect one/all",
    "battery [n]" to "read battery",
    "blue" to "eyes blue",
    "color r g b" to "set RGB",
    "rainbow [r] [ms]" to "rotate colors",
    "flash [n] [ms]" to "white/off flash",
    "stop" to "stop drive",
    "quit" to "exit",
)

fun main(args: Array<String>) {
    System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
    @Suppress("UNUSED_VARIABLE")
    val ignoredArgs = args

    val terminalMode = TerminalMode()
    terminalMode.enterRaw()
    val terminal = StdIoAnsiTerminal()
    requireRealTerminal(terminal)
    val screen = TerminalScreen(terminal)
    screen.startScreen()
    try {
        runBlocking {
            KamigamiTui(screen).run()
        }
    } finally {
        screen.stopScreen()
        terminalMode.restore()
    }
}

private class StdIoAnsiTerminal : ANSITerminal(System.`in`, System.out, Charset.defaultCharset()) {
    override fun findTerminalSize(): TerminalSize =
        currentTerminalSize()
}

private class TerminalMode {
    private val original = runCatching { stty("-g") }.getOrNull()

    fun enterRaw() {
        runCatching { stty("-icanon", "-echo", "icrnl", "min", "1", "time", "0") }
    }

    fun restore() {
        val saved = original
        if (saved != null) {
            runCatching { stty(saved) }
        } else {
            runCatching { stty("sane") }
        }
    }
}

private fun stty(vararg args: String): String {
    val process = ProcessBuilder(listOf("stty") + args)
        .redirectInput(ProcessBuilder.Redirect.INHERIT)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    val output = process.inputStream.bufferedReader().readText().trim()
    process.waitFor()
    return output
}

private fun currentTerminalSize(): TerminalSize {
    tmuxPaneSize()?.let { return it }
    sttySize()?.let { return it }
    tputSize()?.let { return it }
    val cols = System.getenv("COLUMNS")?.toIntOrNull()
    val rows = System.getenv("LINES")?.toIntOrNull()
    return TerminalSize(
        cols?.coerceAtLeast(70) ?: 80,
        rows?.coerceAtLeast(20) ?: 24,
    )
}

private fun sttySize(): TerminalSize? {
    val output = runCatching { stty("size") }.getOrNull() ?: return null
    val parts = output.split(Regex("\\s+"))
    val height = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val width = parts.getOrNull(1)?.toIntOrNull() ?: return null
    return TerminalSize(width.coerceAtLeast(70), height.coerceAtLeast(20))
}

private fun tputSize(): TerminalSize? {
    val height = runCatching { commandOutput("tput", "lines").toIntOrNull() }.getOrNull() ?: return null
    val width = runCatching { commandOutput("tput", "cols").toIntOrNull() }.getOrNull() ?: return null
    return TerminalSize(width.coerceAtLeast(70), height.coerceAtLeast(20))
}

private fun commandOutput(vararg args: String): String {
    val process = ProcessBuilder(*args)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    val output = process.inputStream.bufferedReader().readText().trim()
    process.waitFor()
    return output
}

private fun tmuxPaneSize(): TerminalSize? {
    if (System.getenv("TMUX").isNullOrBlank()) return null
    val output = runCatching {
        ProcessBuilder("tmux", "display-message", "-p", "#{pane_width} #{pane_height}")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
            .also { it.waitFor() }
            .inputStream
            .bufferedReader()
            .readText()
            .trim()
    }.getOrNull() ?: return null
    val parts = output.split(Regex("\\s+"))
    val width = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val height = parts.getOrNull(1)?.toIntOrNull() ?: return null
    return TerminalSize(width.coerceAtLeast(70), height.coerceAtLeast(20))
}

private fun requireRealTerminal(terminal: Terminal) {
    val className = terminal::class.qualifiedName.orEmpty()
    require(!className.contains("swing", ignoreCase = true) && !className.contains("awt", ignoreCase = true)) {
        "SmokeCli must run in the current terminal, but Lanterna selected $className"
    }
}

private enum class Pane(val title: String) {
    Robots("robots"),
    Commands("commands"),
    Bluetooth("bluetooth"),
}

private class KamigamiTui(
    private val screen: Screen,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanner = BluezRobotTransport()
    private val robots = mutableListOf<RobotAdvertisement>()
    private val connectedRobots = mutableListOf<Pair<RobotAdvertisement, BluezRobotTransport>>()
    private val batteryLevels = mutableMapOf<String, Int?>()
    private val commandLines = ArrayDeque<String>()
    private val bluetoothLines = ArrayDeque<String>()
    private val multiEventJobs = mutableListOf<Job>()
    private val lock = Any()
    private var input = ""
    private var escapeSequence = ""
    private var focusedPane = Pane.Robots
    private var robotScroll = 0
    private var commandScroll = 0
    private var bluetoothScroll = 0
    private var running = true

    suspend fun run() {
        appendCommand("Scanning in background. Type commands at the bottom.")
        appendCommand("Tab changes pane. Up/Down scroll. PageUp/PageDown jump.")
        val eventJob = scope.launch {
            scanner.events.collect { event -> appendBluetooth("scanner: $event") }
        }
        val scanJob = scope.launch {
            scanner.scan().collect { robot ->
                synchronized(lock) {
                    val index = robots.indexOfFirst { it.id == robot.id }
                    if (index >= 0) {
                        robots[index] = robot
                    } else {
                        robots += robot
                        commandLines += "Found ${robot.label()}"
                    }
                }
                render()
            }
        }

        render()
        while (running) {
            handleKey(screen.readInput())
        }

        scanJob.cancelAndJoin()
        eventJob.cancelAndJoin()
        multiEventJobs.forEach { it.cancelAndJoin() }
        synchronized(lock) { connectedRobots.toList() }.forEach { (_, transport) ->
            runCatching { transport.writeCommand(KamigamiProtocol.stopDrive()) }
            runCatching { transport.disconnect() }
        }
        scope.cancel()
    }

    private fun handleKey(key: KeyStroke) {
        when (key.keyType) {
            KeyType.Character -> {
                val c = key.character ?: return
                if (handleControlCharacter(c)) {
                    return
                }
                if (key.isCtrlDown && c.lowercaseChar() == 'c') {
                    running = false
                } else {
                    input += c
                    renderInputLine()
                }
            }
            KeyType.Backspace -> {
                input = input.dropLast(1)
                renderInputLine()
            }
            KeyType.Enter -> submitInput()
            KeyType.Tab -> {
                focusedPane = Pane.entries[(focusedPane.ordinal + 1) % Pane.entries.size]
                render()
            }
            KeyType.ReverseTab -> {
                focusedPane = Pane.entries[(focusedPane.ordinal + Pane.entries.size - 1) % Pane.entries.size]
                render()
            }
            KeyType.ArrowUp -> {
                scrollFocused(1)
                render()
            }
            KeyType.ArrowDown -> {
                scrollFocused(-1)
                render()
            }
            KeyType.PageUp -> {
                scrollFocused(8)
                render()
            }
            KeyType.PageDown -> {
                scrollFocused(-8)
                render()
            }
            KeyType.Escape -> escapeSequence = "\u001B"
            KeyType.EOF -> running = false
            else -> Unit
        }
    }

    private fun handleControlCharacter(c: Char): Boolean {
        if (c == '\r' || c == '\n') {
            submitInput()
            return true
        }
        if (c == '\b' || c.code == 127) {
            input = input.dropLast(1)
            renderInputLine()
            return true
        }
        if (escapeSequence.isNotEmpty() || c == '\u001B') {
            escapeSequence += c
            when (escapeSequence) {
                "\u001B[A" -> scrollFocused(1)
                "\u001B[B" -> scrollFocused(-1)
                "\u001B[5~" -> scrollFocused(8)
                "\u001B[6~" -> scrollFocused(-8)
                "\u001B[Z" -> focusedPane = Pane.entries[(focusedPane.ordinal + Pane.entries.size - 1) % Pane.entries.size]
                "\u001B" -> return true
                "\u001B[" -> return true
                "\u001B[5" -> return true
                "\u001B[6" -> return true
                else -> Unit
            }
            escapeSequence = ""
            render()
            return true
        }
        if (c == '\t') {
            focusedPane = Pane.entries[(focusedPane.ordinal + 1) % Pane.entries.size]
            render()
            return true
        }
        return false
    }

    private fun submitInput() {
        val line = input.trim()
        input = ""
        if (line.isBlank()) return
        renderInputLine()
        appendCommand("> $line")
        handleCommand(line)
    }

    private fun handleCommand(line: String) {
        val parts = line.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return
        scope.launch {
            runCatching {
                when (parts[0].lowercase()) {
                    "help", "h", "?" -> commandHelp.forEach { (command, description) -> appendCommand("$command  $description") }
                    "scan", "s" -> appendCommand("Background scan is already active.")
                    "list", "ls" -> listRobots()
                    "connect", "c" -> connectSingle(parts)
                    "connectall", "ca" -> connectAll(parts)
                    "disconnect", "d" -> disconnectRobots(parts.getOrNull(1)?.toIntOrNull())
                    "battery", "b" -> readBattery(parts)
                    "blue" -> writeColor(EyeColor(0, 128, 255), "Wrote blue eyes")
                    "color" -> setColor(parts)
                    "rainbow" -> runRainbow(parts)
                    "flash" -> runFlash(parts)
                    "stop" -> stopRobots()
                    "quit", "q", "exit" -> {
                        disconnectRobots(null)
                        running = false
                    }
                    else -> appendCommand("Unknown command. Type help.")
                }
            }.onFailure { error ->
                appendCommand("error: ${error.shortMessage()}")
                appendBluetooth("command failed: ${error.shortMessage()}")
            }
            render()
        }
    }

    private fun listRobots() {
        val snapshot = synchronized(lock) { robots.toList() }
        if (snapshot.isEmpty()) {
            appendCommand("No devices yet. Background scan is active.")
        } else {
            snapshot.forEachIndexed { index, robot -> appendCommand("$index: ${robot.label()}") }
        }
    }

    private suspend fun connectSingle(parts: List<String>) {
        val robot = synchronized(lock) { robots.getOrNull(parts.getOrNull(1)?.toIntOrNull() ?: -1) }
            ?: error("Usage: connect <number from robots pane>")
        if (synchronized(lock) { connectedRobots.any { it.first.id == robot.id } }) {
            appendCommand("${robot.shortLabel()} is already connected")
            return
        }
        appendCommand("Connecting ${robot.shortLabel()}")
        val transport = BluezRobotTransport()
        val eventJob = scope.launch {
            transport.events.collect { event -> appendBluetooth("${robot.shortLabel()}: $event") }
        }
        if (connectWithRetries(robot, transport, attempts = 5)) {
            if (!writeInitialColor(robot, transport)) {
                eventJob.cancel()
                runCatching { transport.disconnect() }
                appendCommand("Failed ${robot.shortLabel()}: not connected")
                return
            }
            val battery = runCatching { transport.readBatteryLevel() }.getOrNull()
            synchronized(lock) {
                connectedRobots += robot to transport
                batteryLevels[robot.id.value] = battery
                multiEventJobs += eventJob
            }
            appendBluetooth("wrote ${KamigamiProtocol.eyeColor(EyeColor(0, 128, 255)).toHexString()}")
            appendCommand("Connected ${robot.shortLabel()} battery=${battery?.let { "$it%" } ?: "unknown"}")
        } else {
            eventJob.cancel()
            runCatching { transport.disconnect() }
            appendCommand("Failed ${robot.shortLabel()}")
        }
    }

    private suspend fun connectAll(parts: List<String>) {
        val count = parts.getOrNull(1)?.toIntOrNull()
        val attempts = parts.getOrNull(2)?.toIntOrNull() ?: 5
        val pending = synchronized(lock) {
            robots
                .filter { robot -> connectedRobots.none { it.first.id == robot.id } }
                .let { if (count == null) it else it.take(count) }
        }
        if (pending.isEmpty()) {
            appendCommand("No pending robots.")
            return
        }
        appendCommand("Connecting ${pending.size} robot(s) in parallel")
        val connectedCount = coroutineScope {
            pending.map { robot ->
                async {
                    connectForBatch(robot, attempts)
                }
            }.awaitAll().count { it }
        }
        appendCommand("Connected $connectedCount/${pending.size} attempted robot(s); ${synchronized(lock) { connectedRobots.size }} total connected")
    }

    private suspend fun connectForBatch(
        robot: RobotAdvertisement,
        attempts: Int,
    ): Boolean {
        return runCatching {
                val transport = BluezRobotTransport()
                val eventJob = scope.launch {
                    transport.events.collect { event -> appendBluetooth("${robot.shortLabel()}: $event") }
                }
                val connected = if (connectWithRetries(robot, transport, attempts)) {
                    if (!writeInitialColor(robot, transport)) {
                        eventJob.cancel()
                        runCatching { transport.disconnect() }
                        appendCommand("Failed ${robot.shortLabel()}: not connected")
                        return@runCatching false
                    }
                    val battery = runCatching { transport.readBatteryLevel() }.getOrNull()
                    synchronized(lock) {
                        connectedRobots += robot to transport
                        batteryLevels[robot.id.value] = battery
                        multiEventJobs += eventJob
                    }
                    appendCommand("Connected ${robot.shortLabel()} battery=${battery?.let { "$it%" } ?: "unknown"}")
                    true
                } else {
                    eventJob.cancel()
                    runCatching { transport.disconnect() }
                    appendCommand("Failed ${robot.shortLabel()}")
                    false
                }
                render()
                connected
            }.getOrElse { error ->
                appendCommand("Failed ${robot.shortLabel()}: ${error.shortMessage()}")
                appendBluetooth("${robot.shortLabel()} connect failed: ${error.shortMessage()}")
                false
            }
    }

    private suspend fun writeInitialColor(
        robot: RobotAdvertisement,
        transport: BluezRobotTransport,
    ): Boolean {
        val command = KamigamiProtocol.eyeColor(EyeColor(0, 128, 255))
        return runCatching {
            transport.writeCommand(command)
        }.onSuccess {
            appendBluetooth("${robot.shortLabel()} wrote ${command.toHexString()}")
        }.onFailure { error ->
            appendBluetooth("${robot.shortLabel()} initial write failed: ${error.shortMessage()}")
        }.isSuccess
    }

    private suspend fun readBattery(parts: List<String>) {
        val index = parts.getOrNull(1)?.toIntOrNull()
        val targets = synchronized(lock) {
            if (index == null) {
                connectedRobots.toList()
            } else {
                listOfNotNull(connectedRobots.find { it.first == robots.getOrNull(index) })
            }
        }
        if (targets.isEmpty()) {
            appendCommand("No connected robot for battery read")
            return
        }
        targets.forEach { (robot, transport) ->
            val battery = runCatching { transport.readBatteryLevel() }.getOrNull()
            synchronized(lock) { batteryLevels[robot.id.value] = battery }
            appendCommand("${robot.shortLabel()} battery ${battery?.let { "$it%" } ?: "unknown"}")
        }
    }

    private suspend fun setColor(parts: List<String>) {
        val red = parts.getOrNull(1)?.toIntOrNull() ?: error("Usage: color <r> <g> <b>")
        val green = parts.getOrNull(2)?.toIntOrNull() ?: error("Usage: color <r> <g> <b>")
        val blue = parts.getOrNull(3)?.toIntOrNull() ?: error("Usage: color <r> <g> <b>")
        writeColor(EyeColor(red, green, blue), "Wrote color $red,$green,$blue")
    }

    private suspend fun writeColor(color: EyeColor, doneMessage: String) {
        val command = KamigamiProtocol.eyeColor(color)
        activeHandles().forEach { handle ->
            runCatching {
                handle.transport.writeCommand(command)
            }.onFailure { error ->
                appendBluetooth("${handle.label} write failed: ${error.shortMessage()}")
            }
        }
        appendBluetooth("wrote ${command.toHexString()}")
        appendCommand(doneMessage)
    }

    private suspend fun runRainbow(parts: List<String>) {
        val repeats = parts.getOrNull(1)?.toIntOrNull() ?: 3
        val periodMs = parts.getOrNull(2)?.toLongOrNull() ?: 2_000L
        LightShowSession(activeHandles(), ::appendBluetooth)
            .rainbow(repeats, periodMs, reconnectAttempts = 5)
        appendCommand("Rainbow complete")
    }

    private suspend fun runFlash(parts: List<String>) {
        val flashes = parts.getOrNull(1)?.toIntOrNull() ?: 5
        val intervalMs = parts.getOrNull(2)?.toLongOrNull() ?: 1_000L
        LightShowSession(activeHandles(), ::appendBluetooth)
            .flash(flashes, intervalMs, reconnectAttempts = 5)
        appendCommand("Flash complete")
    }

    private suspend fun stopRobots() {
        val command = KamigamiProtocol.stopDrive()
        activeHandles().forEach { handle ->
            runCatching {
                handle.transport.writeCommand(command)
            }.onFailure { error ->
                appendBluetooth("${handle.label} stop failed: ${error.shortMessage()}")
            }
        }
        appendBluetooth("wrote ${command.toHexString()}")
        appendCommand("Wrote stop")
    }

    private suspend fun disconnectRobots(index: Int?) {
        val targets = synchronized(lock) {
            if (index == null) {
                connectedRobots.toList()
            } else {
                listOfNotNull(connectedRobots.find { it.first == robots.getOrNull(index) })
            }
        }
        targets.forEach { (robot, transport) ->
            runCatching { transport.writeCommand(KamigamiProtocol.stopDrive()) }
            runCatching { transport.disconnect() }
            synchronized(lock) {
                connectedRobots.removeAll { it.first.id == robot.id }
                batteryLevels.remove(robot.id.value)
            }
        }
        appendCommand(if (index == null) "Stopped and disconnected all" else "Disconnected ${synchronized(lock) { robots.getOrNull(index)?.shortLabel() } ?: index}")
    }

    private suspend fun connectWithRetries(
        robot: RobotAdvertisement,
        transport: BluezRobotTransport,
        attempts: Int,
    ): Boolean {
        repeat(attempts) { attemptIndex ->
            val attempt = attemptIndex + 1
            runCatching {
                transport.connect(robot.id)
            }.onSuccess {
                appendBluetooth("connected ${robot.shortLabel()} on attempt $attempt")
                return true
            }.onFailure { error ->
                appendBluetooth("${robot.shortLabel()} connect attempt $attempt failed: ${error.message}")
                runCatching { transport.disconnect() }
                delay(1_000)
            }
        }
        return false
    }

    private fun activeHandles(): List<RobotHandle> =
        synchronized(lock) {
            if (connectedRobots.isEmpty()) {
                error("No connected robot. Run connect <n> or connectall first.")
            }
            connectedRobots.map { (robot, transport) -> RobotHandle(robot.id, robot.shortLabel(), transport) }
        }

    private fun activeTransports(): List<BluezRobotTransport> =
        synchronized(lock) {
            if (connectedRobots.isEmpty()) {
                error("No connected robot. Run connect <n> or connectall first.")
            }
            connectedRobots.map { it.second }
        }

    private fun appendCommand(message: String) {
        synchronized(lock) {
            message.lineSequence().forEach { commandLines += it }
            while (commandLines.size > 500) commandLines.removeFirst()
            commandScroll = 0
        }
        render()
    }

    private fun appendBluetooth(message: String) {
        synchronized(lock) {
            message.lineSequence().forEach { bluetoothLines += it }
            while (bluetoothLines.size > 1000) bluetoothLines.removeFirst()
            bluetoothScroll = 0
        }
        render()
    }

    private fun scrollFocused(delta: Int) {
        synchronized(lock) {
            when (focusedPane) {
                Pane.Robots -> robotScroll = (robotScroll + delta).coerceAtLeast(0)
                Pane.Commands -> commandScroll = (commandScroll + delta).coerceAtLeast(0)
                Pane.Bluetooth -> bluetoothScroll = (bluetoothScroll + delta).coerceAtLeast(0)
            }
        }
    }

    private fun render() {
        synchronized(lock) {
            screen.doResizeIfNecessary()
            val size = currentTerminalSize()
            val width = size.columns.coerceAtLeast(70)
            val height = size.rows.coerceAtLeast(20)
            val leftWidth = (width * 0.43).toInt().coerceIn(30, width - 25)
            val rightWidth = width - leftWidth - 1
            val bodyTop = 1
            val inputY = height - 2
            val statusY = height - 1
            val bodyHeight = inputY - bodyTop
            val robotsHeight = (bodyHeight / 2).coerceAtLeast(6)
            val commandsHeight = bodyHeight - robotsHeight

            val g = screen.newTextGraphics()
            g.fill(' ')
            g.backgroundColor = TextColor.ANSI.BLACK
            g.foregroundColor = TextColor.ANSI.WHITE
            g.putString(0, 0, "Open Kamigami TUI".fit(width), SGR.BOLD)

            drawPane(
                x = 0,
                y = bodyTop,
                w = leftWidth,
                h = robotsHeight,
                title = "robots",
                active = focusedPane == Pane.Robots,
                lines = robotLines(),
                scroll = robotScroll,
            )
            drawPane(
                x = 0,
                y = bodyTop + robotsHeight,
                w = leftWidth,
                h = commandsHeight,
                title = "commands",
                active = focusedPane == Pane.Commands,
                lines = commandLines.toList(),
                scroll = commandScroll,
            )
            drawPane(
                x = leftWidth + 1,
                y = bodyTop,
                w = rightWidth,
                h = bodyHeight,
                title = "bluetooth",
                active = focusedPane == Pane.Bluetooth,
                lines = bluetoothLines.toList(),
                scroll = bluetoothScroll,
            )

            g.foregroundColor = TextColor.ANSI.WHITE
            g.putString(0, inputY, ("> $input").fit(width))
            g.putString(0, statusY, "Tab pane | Up/Down scroll | PgUp/PgDn jump | commands: help, connect <n>, disconnect <n>, quit".fit(width), SGR.BOLD)
            screen.cursorPosition = TerminalPosition((2 + input.length).coerceAtMost(width - 1), inputY)
            screen.refresh(RefreshType.DELTA)
        }
    }

    private fun renderInputLine() {
        synchronized(lock) {
            val size = currentTerminalSize()
            val width = size.columns.coerceAtLeast(70)
            val inputY = size.rows.coerceAtLeast(20) - 2
            val g = screen.newTextGraphics()
            g.backgroundColor = TextColor.ANSI.BLACK
            g.foregroundColor = TextColor.ANSI.WHITE
            g.putString(0, inputY, " ".repeat(width))
            g.putString(0, inputY, ("> $input").fit(width))
            screen.cursorPosition = TerminalPosition((2 + input.length).coerceAtMost(width - 1), inputY)
            screen.refresh(RefreshType.DELTA)
        }
    }

    private fun drawPane(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        title: String,
        active: Boolean,
        lines: List<String>,
        scroll: Int,
    ) {
        val g = screen.newTextGraphics()
        val border = if (active) '#' else '-'
        val side = if (active) '#' else '|'
        g.foregroundColor = if (active) TextColor.ANSI.CYAN else TextColor.ANSI.WHITE
        g.drawLine(x, y, x + w - 1, y, border)
        g.drawLine(x, y + h - 1, x + w - 1, y + h - 1, border)
        g.drawLine(x, y, x, y + h - 1, side)
        g.drawLine(x + w - 1, y, x + w - 1, y + h - 1, side)
        g.putString(x + 2, y, " $title ")

        g.foregroundColor = TextColor.ANSI.WHITE
        val contentHeight = (h - 2).coerceAtLeast(0)
        val visible = lines.takeLast(contentHeight + scroll).dropLast(scroll)
        repeat(contentHeight) { row ->
            val text = visible.getOrNull(row).orEmpty().fit(w - 2)
            g.putString(x + 1, y + 1 + row, text)
        }
    }

    private fun robotLines(): List<String> {
        if (robots.isEmpty()) return listOf("Scanning...")
        return robots.mapIndexed { index, robot ->
            val connected = connectedRobots.any { it.first.id == robot.id }
            val battery = batteryLevels[robot.id.value]?.let { "$it%" } ?: "?"
            val status = if (connected) "connected" else "discovered"
            "$index ${robot.name ?: "robot"} RSSI=${robot.rssi ?: "?"} batt=$battery $status"
        }
    }
}

private fun String.fit(width: Int): String {
    val clean = replace(Regex("\\p{Cntrl}"), "")
    return if (clean.length > width) clean.take((width - 1).coerceAtLeast(0)) + "~" else clean.padEnd(width)
}

private fun RobotAdvertisement.label(): String =
    "${name ?: "robot"} ${id.value} RSSI=${rssi ?: "?"}"

private fun RobotAdvertisement.shortLabel(): String =
    "${name ?: "robot"}:${id.value.substringAfterLast('_')}"

private fun Throwable.shortMessage(): String =
    message?.takeIf { it.isNotBlank() } ?: this::class.simpleName ?: "unknown error"
