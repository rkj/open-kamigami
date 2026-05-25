package openkamigami.transport

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import openkamigami.protocol.KamigamiAdvertisement
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.KamigamiUuids
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.ObjectManager
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.errors.NoReply
import org.freedesktop.dbus.types.Variant

class BluezRobotTransport : RobotTransport {
    private val eventsSink = MutableSharedFlow<RobotEvent>(extraBufferCapacity = 64)
    private val connection: DBusConnection = DBusConnectionBuilder.forSystemBus().build()
    private val objectManager: ObjectManager = connection.getRemoteObject(BLUEZ, "/", ObjectManager::class.java)

    private var adapterPath: String? = null
    private var connectedDevicePath: String? = null
    private var commandCharacteristicPath: String? = null

    override val events: Flow<RobotEvent> = eventsSink.asSharedFlow()

    override suspend fun scan(): Flow<RobotAdvertisement> = flow {
        val adapter = adapter()
        adapter.StartDiscovery()
        eventsSink.tryEmit(RobotEvent.Log("BlueZ discovery started"))
        try {
            val seen = mutableSetOf<String>()
            while (true) {
                discoverDevices().forEach { advertisement ->
                    if (seen.add(advertisement.id.value)) {
                        emit(advertisement)
                    }
                }
                delay(500)
            }
        } finally {
            runCatching { adapter.StopDiscovery() }
            eventsSink.tryEmit(RobotEvent.Log("BlueZ discovery stopped"))
        }
    }

    override suspend fun connect(id: RobotId) {
        val device = connection.getRemoteObject(BLUEZ, id.value, Device1::class.java)
        eventsSink.tryEmit(RobotEvent.Log("BlueZ connecting to ${id.value}"))
        runCatching {
            device.Connect()
        }.onFailure { error ->
            if (error is NoReply) {
                eventsSink.tryEmit(RobotEvent.Log("BlueZ Connect timed out; checking whether services appeared anyway"))
            } else {
                throw error
            }
        }
        connectedDevicePath = id.value
        val characteristic = waitForCommandCharacteristic(id.value)
            ?: error("Robot command characteristic not found under ${id.value}")
        commandCharacteristicPath = characteristic
        eventsSink.tryEmit(RobotEvent.Connected(id))
        eventsSink.tryEmit(RobotEvent.ServicesReady(id))
    }

    override suspend fun writeCommand(bytes: ByteArray) {
        val path = requireNotNull(commandCharacteristicPath) { "Robot command characteristic is not ready" }
        val characteristic = connection.getRemoteObject(BLUEZ, path, GattCharacteristic1::class.java)
        characteristic.WriteValue(bytes, emptyMap())
        eventsSink.tryEmit(RobotEvent.CommandWritten(bytes))
    }

    override suspend fun disconnect() {
        runCatching { writeCommand(KamigamiProtocol.stopDrive()) }
        val path = connectedDevicePath
        if (path != null) {
            runCatching {
                connection.getRemoteObject(BLUEZ, path, Device1::class.java).Disconnect()
            }
        }
        eventsSink.tryEmit(RobotEvent.Disconnected(path?.let(::RobotId), "Disconnected"))
        connectedDevicePath = null
        commandCharacteristicPath = null
    }

    suspend fun readBatteryLevel(): Int? {
        val devicePath = connectedDevicePath ?: return null
        val path = findBatteryCharacteristic(devicePath) ?: return null
        val characteristic = connection.getRemoteObject(BLUEZ, path, GattCharacteristic1::class.java)
        return characteristic.ReadValue(emptyMap()).firstOrNull()?.toInt()?.and(0xFF)
    }

    private fun adapter(): Adapter1 {
        val path = adapterPath ?: findObjectsByInterface(ADAPTER_IFACE).keys.firstOrNull()?.path
            ?: error("No BlueZ adapter found")
        adapterPath = path
        return connection.getRemoteObject(BLUEZ, path, Adapter1::class.java)
    }

    private fun discoverDevices(): List<RobotAdvertisement> =
        findObjectsByInterface(DEVICE_IFACE).mapNotNull { (path, interfaces) ->
            val properties = interfaces[DEVICE_IFACE].orEmpty()
            val name = properties.string("Name") ?: properties.string("Alias")
            val rssi = properties.short("RSSI")?.toInt()
            val uuids = properties.stringList("UUIDs")
            val hasManufacturerData = properties.hasManufacturerData()
            val looksLikeRobot = uuids.any { it.equals(KamigamiUuids.ROBOT_SERVICE, ignoreCase = true) } ||
                hasManufacturerData ||
                name?.contains("kamigami", ignoreCase = true) == true
            if (looksLikeRobot) {
                RobotAdvertisement(RobotId(path.path), name, rssi)
            } else {
                null
            }
        }

    private suspend fun waitForCommandCharacteristic(devicePath: String): String? {
        repeat(20) {
            findCommandCharacteristic(devicePath)?.let { return it }
            delay(500)
        }
        return null
    }

    private fun findCommandCharacteristic(devicePath: String): String? =
        findObjectsByInterface(GATT_CHARACTERISTIC_IFACE).firstNotNullOfOrNull { (path, interfaces) ->
            val uuid = interfaces[GATT_CHARACTERISTIC_IFACE].orEmpty().string("UUID")
            path.path.takeIf {
                it.startsWith(devicePath) && uuid.equals(KamigamiUuids.COMMAND_WRITE, ignoreCase = true)
            }
        }

    private fun findBatteryCharacteristic(devicePath: String): String? =
        findObjectsByInterface(GATT_CHARACTERISTIC_IFACE).firstNotNullOfOrNull { (path, interfaces) ->
            val uuid = interfaces[GATT_CHARACTERISTIC_IFACE].orEmpty().string("UUID")
            path.path.takeIf {
                it.startsWith(devicePath) && uuid.equals(KamigamiUuids.BATTERY_LEVEL, ignoreCase = true)
            }
        }

    private fun findObjectsByInterface(interfaceName: String): Map<DBusPath, Map<String, Map<String, Variant<*>>>> =
        objectManager.GetManagedObjects().filterValues { it.containsKey(interfaceName) }

    private fun Map<String, Variant<*>>.string(key: String): String? = this[key]?.value as? String

    private fun Map<String, Variant<*>>.short(key: String): Short? = this[key]?.value as? Short

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Variant<*>>.stringList(key: String): List<String> =
        this[key]?.value as? List<String> ?: emptyList()

    private fun Map<String, Variant<*>>.hasManufacturerData(): Boolean {
        val data = this["ManufacturerData"]?.value as? Map<*, *> ?: return false
        return data.keys.any { key ->
            key == KamigamiAdvertisement.MANUFACTURER_ID ||
                key == KamigamiAdvertisement.MANUFACTURER_ID.toShort() ||
                key.toString().equals(KamigamiAdvertisement.MANUFACTURER_ID.toString(), ignoreCase = true)
        }
    }

    companion object {
        private const val BLUEZ = "org.bluez"
        private const val ADAPTER_IFACE = "org.bluez.Adapter1"
        private const val DEVICE_IFACE = "org.bluez.Device1"
        private const val GATT_CHARACTERISTIC_IFACE = "org.bluez.GattCharacteristic1"
    }
}

@DBusInterfaceName("org.bluez.Adapter1")
interface Adapter1 : DBusInterface {
    fun StartDiscovery()
    fun StopDiscovery()
}

@DBusInterfaceName("org.bluez.Device1")
interface Device1 : DBusInterface {
    fun Connect()
    fun Disconnect()
}

@DBusInterfaceName("org.bluez.GattCharacteristic1")
interface GattCharacteristic1 : DBusInterface {
    fun WriteValue(value: ByteArray, options: Map<String, Variant<*>>)
    fun ReadValue(options: Map<String, Variant<*>>): ByteArray
}
