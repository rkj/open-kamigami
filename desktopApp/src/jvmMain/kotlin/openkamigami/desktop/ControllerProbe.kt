package openkamigami.desktop

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) = runBlocking {
    val seconds = args.getOrNull(0)?.toLongOrNull() ?: 8L
    val backend = createDesktopControllerBackend { message -> println(message) }
    backend.use {
        println("Polling ${backend.name} for $seconds second(s)")
        repeat(seconds.toInt().coerceAtLeast(1) * 10) {
            val devices = backend.discover()
            if (devices.isEmpty()) {
                println("No controllers")
            } else {
                val states = backend.poll().associateBy { it.device.id }
                devices.forEach { device ->
                    val input = states[device.id]?.input
                    println(
                        "${device.name} ${device.path} " +
                            "forward=${input?.forward?.format2() ?: "?"} " +
                            "turn=${input?.turn?.format2() ?: "?"}",
                    )
                }
            }
            delay(100)
        }
    }
}
