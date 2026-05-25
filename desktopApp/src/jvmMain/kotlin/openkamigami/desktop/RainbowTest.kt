package openkamigami.desktop

import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import openkamigami.protocol.KamigamiProtocol
import openkamigami.session.LightShowPalette
import openkamigami.session.LightShowSession
import openkamigami.session.RobotHandle
import openkamigami.transport.BluezRobotTransport
import openkamigami.transport.RobotAdvertisement

fun main(args: Array<String>) = runBlocking {
    val targetRobots = args.getOrNull(0)?.toIntOrNull() ?: 6
    val repeatsPerColor = args.getOrNull(1)?.toIntOrNull() ?: 3
    val periodMs = args.getOrNull(2)?.toLongOrNull() ?: 2_000L
    val scanSeconds = args.getOrNull(3)?.toLongOrNull() ?: 20L
    val connectAttempts = args.getOrNull(4)?.toIntOrNull() ?: 5
    val cycles = LightShowPalette.rainbow.size * repeatsPerColor

    println("Open Kamigami multi-robot rainbow test")
    println("Target robots: $targetRobots")
    println("Rainbow cycles: $cycles (${LightShowPalette.rainbow.size} colors x $repeatsPerColor repeats)")
    println("Scanning for up to $scanSeconds seconds...")

    val scanner = BluezRobotTransport()
    val robots = mutableListOf<RobotAdvertisement>()
    val scannerEventJob = launch {
        scanner.events.collect { println("scanner event: $it") }
    }
    val scanJob = launch {
        scanner.scan().collect { robot ->
            if (robots.none { it.id == robot.id }) {
                robots += robot
                println("${robots.lastIndex}: ${robot.label()}")
            }
        }
    }

    val scanDeadline = System.currentTimeMillis() + scanSeconds * 1_000L
    while (robots.size < targetRobots && System.currentTimeMillis() < scanDeadline) {
        delay(250)
    }
    if (robots.size < targetRobots) {
        println("Only found ${robots.size}/$targetRobots robot(s); continuing with connect attempts while discovery stays active.")
    }

    if (robots.isEmpty()) {
        scanJob.cancelAndJoin()
        scannerEventJob.cancelAndJoin()
        println("No Kamigami-like BLE devices found.")
        return@runBlocking
    }

    val connected = mutableListOf<Pair<RobotAdvertisement, BluezRobotTransport>>()
    val eventJobs = mutableListOf<kotlinx.coroutines.Job>()

    try {
        var round = 1
        while (connected.size < targetRobots && System.currentTimeMillis() < scanDeadline + 30_000L) {
            val pending = robots
                .filter { candidate -> connected.none { it.first.id == candidate.id } }
                .take(targetRobots - connected.size)

            if (pending.isEmpty()) {
                delay(500)
                continue
            }

            println("Connect round $round: ${connected.size}/$targetRobots connected, ${pending.size} pending")
            pending.forEach { robot ->
                val transport = BluezRobotTransport()
                eventJobs += launch {
                    transport.events.collect { event -> println("${robot.shortLabel()} event: $event") }
                }
                println("Connecting ${robot.label()}")
                if (connectWithRetries(robot, transport, connectAttempts)) {
                    connected += robot to transport
                } else {
                    println("Skipping ${robot.shortLabel()} for this round: all $connectAttempts connect attempts failed")
                    runCatching { transport.disconnect() }
                }
            }
            round += 1
        }

        if (connected.size < targetRobots) {
            error("Connected ${connected.size}/$targetRobots robot(s); refusing to run incomplete rainbow test")
        }
        if (connected.isEmpty()) {
            println("No robots connected")
            return@runBlocking
        }

        println("Connected ${connected.size}/$targetRobots robot(s); starting rainbow")
        val lightShow = LightShowSession(
            connected.map { (robot, transport) -> RobotHandle(robot.id, robot.shortLabel(), transport) },
            ::println,
        )
        lightShow.rainbow(repeatsPerColor, periodMs, connectAttempts)
        lightShow.flash(flashes = 5, intervalMs = 1_000, reconnectAttempts = connectAttempts)
    } finally {
        runCatching { scanJob.cancelAndJoin() }
        runCatching { scannerEventJob.cancelAndJoin() }
        println("Stopping and disconnecting ${connected.size} connected robot(s)")
        connected.forEach { (_, transport) ->
            runCatching { transport.writeCommand(KamigamiProtocol.stopDrive()) }
            runCatching { transport.disconnect() }
        }
        eventJobs.forEach { it.cancelAndJoin() }
    }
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
            println("Connected ${robot.shortLabel()} on attempt $attempt")
            return true
        }.onFailure { error ->
            println("${robot.shortLabel()} connect attempt $attempt failed: ${error.message}")
            runCatching { transport.disconnect() }
            delay(1_000)
        }
    }
    return false
}

private fun RobotAdvertisement.label(): String =
    "${name ?: "robot"} ${id.value} RSSI=${rssi ?: "?"}"

private fun RobotAdvertisement.shortLabel(): String =
    "${name ?: "robot"}:${id.value.substringAfterLast('_')}"
