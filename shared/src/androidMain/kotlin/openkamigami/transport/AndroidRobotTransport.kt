package openkamigami.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import openkamigami.protocol.KamigamiAdvertisement
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.KamigamiUuids
import java.util.UUID

@SuppressLint("MissingPermission")
class AndroidRobotTransport(
    private val context: Context,
) : RobotTransport {
    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
    private val eventsSink = MutableSharedFlow<RobotEvent>(extraBufferCapacity = 64)

    private var gatt: BluetoothGatt? = null
    private var commandCharacteristic: BluetoothGattCharacteristic? = null
    private var notificationCharacteristic: BluetoothGattCharacteristic? = null
    private var connectedRobotId: RobotId? = null
    private var connectWaiter: CompletableDeferred<Unit>? = null
    private var writeWaiter: CompletableDeferred<Unit>? = null
    private val operations = Mutex()

    override val events: Flow<RobotEvent> = eventsSink.asSharedFlow()

    override suspend fun scan(): Flow<RobotAdvertisement> = callbackFlow {
        val scanner = bluetoothManager?.adapter?.bluetoothLeScanner
            ?: error("Turn on Bluetooth to find your robot")
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (result.looksLikeRobot()) {
                    trySend(result.toAdvertisement())
                }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.filter { it.looksLikeRobot() }.forEach { trySend(it.toAdvertisement()) }
            }

            override fun onScanFailed(errorCode: Int) {
                eventsSink.tryEmit(RobotEvent.Failure("Android BLE scan failed: $errorCode"))
                close(IllegalStateException("Android BLE scan failed: $errorCode"))
            }
        }

        scanner.startScan(null, settings, callback)
        eventsSink.tryEmit(RobotEvent.Log("Android scan started"))
        awaitClose {
            scanner.stopScan(callback)
            eventsSink.tryEmit(RobotEvent.Log("Android scan stopped"))
        }
    }

    override suspend fun connect(id: RobotId) = operations.withLock {
        disconnectLocked()
        val device = requireNotNull(bluetoothManager?.adapter) { "Bluetooth is unavailable" }
            .getRemoteDevice(id.value)
        val waiter = CompletableDeferred<Unit>()
        connectWaiter = waiter
        connectedRobotId = id
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        eventsSink.tryEmit(RobotEvent.Log("Connecting to ${id.value}"))
        try {
            withTimeout(20_000) { waiter.await() }
        } catch (error: Throwable) {
            closeGatt()
            throw error
        } finally {
            connectWaiter = null
        }
    }

    override suspend fun writeCommand(bytes: ByteArray) = operations.withLock {
        writeCommandLocked(bytes)
    }

    private suspend fun writeCommandLocked(bytes: ByteArray): Unit = withContext(NonCancellable) {
        val characteristic = requireNotNull(commandCharacteristic) { "Robot command characteristic is not ready" }
        val activeGatt = requireNotNull(gatt) { "Robot is not connected" }
        val waiter = CompletableDeferred<Unit>()
        writeWaiter = waiter
        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            activeGatt.writeCharacteristic(characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.setValue(bytes)
            @Suppress("DEPRECATION")
            activeGatt.writeCharacteristic(characteristic)
        }
        try {
            check(accepted) { "Android rejected GATT write" }
            withTimeout(5_000) { waiter.await() }
        } catch (error: Throwable) {
            // A late callback must never complete a subsequent command's waiter.
            closeGatt()
            throw error
        } finally {
            writeWaiter = null
        }
    }

    override suspend fun disconnect() = withContext(NonCancellable) {
        operations.withLock { disconnectLocked() }
    }

    private suspend fun disconnectLocked() {
        val activeGatt = gatt
        if (activeGatt != null && commandCharacteristic != null) {
            runCatching { writeCommandLocked(KamigamiProtocol.stopDrive()) }
        }
        val robotId = connectedRobotId
        closeGatt()
        if (robotId != null) eventsSink.tryEmit(RobotEvent.Disconnected(robotId, "Disconnected"))
    }

    private fun closeGatt() {
        val activeGatt = gatt
        gatt = null
        runCatching { activeGatt?.disconnect() }
        activeGatt?.close()
        commandCharacteristic = null
        notificationCharacteristic = null
        connectedRobotId = null
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== this@AndroidRobotTransport.gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val message = "Android GATT connection failed: status=$status"
                eventsSink.tryEmit(RobotEvent.Failure(message))
                connectWaiter?.completeExceptionally(IllegalStateException(message))
                writeWaiter?.completeExceptionally(IllegalStateException(message))
                closeGatt()
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    eventsSink.tryEmit(RobotEvent.Connected(RobotId(gatt.device.address)))
                    if (!gatt.discoverServices()) {
                        connectWaiter?.completeExceptionally(IllegalStateException("Service discovery was rejected"))
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    eventsSink.tryEmit(RobotEvent.Disconnected(connectedRobotId, "Disconnected"))
                    val error = IllegalStateException("Robot disconnected")
                    connectWaiter?.completeExceptionally(error)
                    writeWaiter?.completeExceptionally(error)
                    closeGatt()
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== this@AndroidRobotTransport.gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val message = "Android service discovery failed: status=$status"
                eventsSink.tryEmit(RobotEvent.Failure(message))
                connectWaiter?.completeExceptionally(IllegalStateException(message))
                return
            }
            val service = gatt.getService(UUID.fromString(KamigamiUuids.ROBOT_SERVICE))
            val characteristic = service?.getCharacteristic(UUID.fromString(KamigamiUuids.COMMAND_WRITE))
            val notifyCharacteristic = service?.getCharacteristic(UUID.fromString(KamigamiUuids.NOTIFICATION))
            if (characteristic == null) {
                val message = "Robot command characteristic not found"
                eventsSink.tryEmit(RobotEvent.Failure(message))
                connectWaiter?.completeExceptionally(IllegalStateException(message))
                return
            }
            commandCharacteristic = characteristic
            notificationCharacteristic = notifyCharacteristic
            if (notifyCharacteristic != null) {
                runCatching { enableNotifications(gatt, notifyCharacteristic) }
                    .onFailure { connectWaiter?.completeExceptionally(it) }
            } else {
                eventsSink.tryEmit(RobotEvent.Log("Robot notification characteristic not found"))
                servicesReady(gatt)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== this@AndroidRobotTransport.gatt) return
            if (descriptor.uuid != UUID.fromString(KamigamiUuids.CCCD)) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                servicesReady(gatt)
            } else {
                connectWaiter?.completeExceptionally(IllegalStateException("Notification setup failed: $status"))
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (gatt !== this@AndroidRobotTransport.gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                eventsSink.tryEmit(RobotEvent.CommandWritten(characteristic.value ?: byteArrayOf()))
                writeWaiter?.complete(Unit)
            } else {
                val message = "Android GATT write failed: status=$status"
                eventsSink.tryEmit(RobotEvent.Failure(message))
                writeWaiter?.completeExceptionally(IllegalStateException(message))
            }
        }

        @Deprecated("Deprecated in Android 13")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (gatt !== this@AndroidRobotTransport.gatt) return
            characteristic.value?.let(::emitNotification)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (gatt !== this@AndroidRobotTransport.gatt) return
            emitNotification(value)
        }
    }

    private fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        check(gatt.setCharacteristicNotification(characteristic, true)) { "Notification registration failed" }
        val descriptor = requireNotNull(characteristic.getDescriptor(UUID.fromString(KamigamiUuids.CCCD))) {
            "Robot notification descriptor not found"
        }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        check(accepted) { "Android rejected notification setup" }
    }

    private fun servicesReady(gatt: BluetoothGatt) {
        eventsSink.tryEmit(RobotEvent.ServicesReady(RobotId(gatt.device.address)))
        connectWaiter?.complete(Unit)
    }

    private fun emitNotification(value: ByteArray) {
        eventsSink.tryEmit(RobotEvent.NotificationReceived(value))
        KamigamiProtocol.parseInfraredNotification(value)?.let { infrared ->
            eventsSink.tryEmit(RobotEvent.InfraredReceived(infrared))
        }
    }

    private fun ScanResult.toAdvertisement(): RobotAdvertisement =
        RobotAdvertisement(
            id = RobotId(device.address),
            name = scanRecord?.deviceName ?: device.name,
            rssi = rssi,
        )

    private fun ScanResult.looksLikeRobot(): Boolean {
        val record = scanRecord ?: return false
        val hasManufacturerData = record.getManufacturerSpecificData(KamigamiAdvertisement.MANUFACTURER_ID) != null
        val hasRobotService = record.serviceUuids.orEmpty()
            .any { it.uuid.toString().equals(KamigamiUuids.ROBOT_SERVICE, ignoreCase = true) }
        val hasRobotName = (record.deviceName ?: device.name)
            ?.contains("kamigami", ignoreCase = true) == true
        return hasManufacturerData || hasRobotService || hasRobotName
    }
}
