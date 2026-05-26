package openkamigami.controller

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import openkamigami.control.DriveCommandLimiter
import openkamigami.control.DriveInput
import openkamigami.protocol.EyeColor
import openkamigami.protocol.KamigamiProtocol
import openkamigami.protocol.toHexString
import openkamigami.session.LightShowSession
import openkamigami.session.RobotHandle
import openkamigami.session.SmokeTestSession
import openkamigami.transport.AndroidRobotTransport
import openkamigami.transport.RobotAdvertisement

class MainActivity : Activity(), CoroutineScope by MainScope() {
    private lateinit var transport: AndroidRobotTransport
    private lateinit var session: SmokeTestSession
    private lateinit var logView: TextView
    private var discovered: RobotAdvertisement? = null
    private var eventJob: Job? = null
    private val driveLimiter = DriveCommandLimiter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        transport = AndroidRobotTransport(this)
        session = SmokeTestSession(transport)
        setContentView(buildView())
        requestNeededPermissions()
        eventJob = launch {
            transport.events.collect { appendLog(it.toString()) }
        }
    }

    override fun onDestroy() {
        sendStopDrive()
        launch { session.stopAndDisconnect() }
        eventJob?.cancel()
        cancel()
        super.onDestroy()
    }

    override fun onPause() {
        sendStopDrive()
        super.onPause()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_MOVE &&
            event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
        ) {
            sendDriveInput(
                DriveInput(
                    forward = -event.centeredAxis(MotionEvent.AXIS_Y),
                    turn = event.centeredAxis(MotionEvent.AXIS_X),
                ),
            )
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.source and InputDevice.SOURCE_GAMEPAD != InputDevice.SOURCE_GAMEPAD &&
            event.source and InputDevice.SOURCE_DPAD != InputDevice.SOURCE_DPAD
        ) {
            return super.dispatchKeyEvent(event)
        }
        val pressed = event.action == KeyEvent.ACTION_DOWN
        val input = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> DriveInput(if (pressed) 1f else 0f, 0f)
            KeyEvent.KEYCODE_DPAD_DOWN -> DriveInput(if (pressed) -1f else 0f, 0f)
            KeyEvent.KEYCODE_DPAD_LEFT -> DriveInput(0f, if (pressed) -1f else 0f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> DriveInput(0f, if (pressed) 1f else 0f)
            else -> return super.dispatchKeyEvent(event)
        }
        sendDriveInput(input)
        return true
    }

    private fun buildView(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        val scan = Button(this).apply {
            text = "Scan"
            setOnClickListener { scanForRobot() }
        }
        val connect = Button(this).apply {
            text = "Connect + blue eyes"
            setOnClickListener { connectAndSetEyes() }
        }
        val stop = Button(this).apply {
            text = "Stop + disconnect"
            setOnClickListener { launch { session.stopAndDisconnect(); appendLog("Stopped and disconnected") } }
        }
        val rainbow = Button(this).apply {
            text = "Rainbow"
            setOnClickListener { runRainbow() }
        }
        val flash = Button(this).apply {
            text = "Flash"
            setOnClickListener { runFlash() }
        }
        val drivePad = DrivePadView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                360,
            )
            onInput = ::sendDriveInput
        }
        val driveHint = TextView(this).apply {
            text = "Drive: touch pad or connected Android gamepad left stick"
            textSize = 14f
        }
        logView = TextView(this).apply {
            text = "Open Kamigami Android smoke test\n"
            textSize = 14f
        }
        val scroll = ScrollView(this).apply {
            addView(logView)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        root.addView(scan)
        root.addView(connect)
        root.addView(rainbow)
        root.addView(flash)
        root.addView(driveHint)
        root.addView(drivePad)
        root.addView(stop)
        root.addView(scroll)
        return root
    }

    private fun requestNeededPermissions() {
        val permissions = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (permissions.isNotEmpty()) {
            requestPermissions(permissions.toTypedArray(), 100)
        }
    }

    private fun scanForRobot() {
        launch {
            appendLog("Scanning for robot...")
            val result = withTimeoutOrNull(10_000) {
                transport.scan().first()
            }
            discovered = result
            appendLog(
                if (result == null) {
                    "No robot found in 10 seconds"
                } else {
                    "Found ${result.name ?: "robot"} at ${result.id.value} RSSI=${result.rssi}"
                },
            )
        }
    }

    private fun connectAndSetEyes() {
        val robot = discovered
        if (robot == null) {
            appendLog("Scan first; no robot selected")
            return
        }
        launch {
            appendLog("Connecting to ${robot.id.value}")
            runCatching {
                session.connectAndSetEyeColor(robot.id, EyeColor(0, 128, 255))
            }.onSuccess {
                appendLog("Wrote ${KamigamiProtocol.eyeColor(EyeColor(0, 128, 255)).toHexString()}")
            }.onFailure {
                appendLog("Failed: ${it.message}")
            }
        }
    }

    private fun runRainbow() {
        val robot = discovered
        if (robot == null) {
            appendLog("Scan and connect first; no robot selected")
            return
        }
        launch {
            runCatching {
                LightShowSession(listOf(robot.handle()), ::appendLog)
                    .rainbow(repeatsPerColor = 3, periodMs = 2_000, reconnectAttempts = 1)
            }.onFailure {
                appendLog("Rainbow failed: ${it.message}")
            }
        }
    }

    private fun runFlash() {
        val robot = discovered
        if (robot == null) {
            appendLog("Scan and connect first; no robot selected")
            return
        }
        launch {
            runCatching {
                LightShowSession(listOf(robot.handle()), ::appendLog)
                    .flash(flashes = 5, intervalMs = 1_000, reconnectAttempts = 1)
            }.onFailure {
                appendLog("Flash failed: ${it.message}")
            }
        }
    }

    private fun sendDriveInput(input: DriveInput) {
        val packet = driveLimiter.nextPacket(input, System.currentTimeMillis()) ?: return
        launch {
            runCatching {
                transport.writeCommand(packet)
            }.onFailure {
                appendLog("Drive failed: ${it.message}")
            }
        }
    }

    private fun sendStopDrive() {
        val packet = driveLimiter.forceStopPacket(System.currentTimeMillis())
        launch {
            runCatching {
                transport.writeCommand(packet)
            }
        }
    }

    private fun RobotAdvertisement.handle(): RobotHandle =
        RobotHandle(id, "${name ?: "robot"}:${id.value.substringAfterLast(':')}", transport)

    private fun appendLog(message: String) {
        runOnUiThread {
            logView.append("$message\n")
        }
    }

    private fun MotionEvent.centeredAxis(axis: Int): Float {
        val range = device?.getMotionRange(axis, source)
        val value = getAxisValue(axis)
        return if (range != null && kotlin.math.abs(value) <= range.flat) 0f else value.coerceIn(-1f, 1f)
    }
}

private class DrivePadView(context: android.content.Context) : View(context) {
    var onInput: (DriveInput) -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var knobX = 0f
    private var knobY = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val centerX = width / 2f
        val centerY = height / 2f
        val radius = kotlin.math.min(width, height) * 0.35f
        if (knobX == 0f && knobY == 0f) {
            knobX = centerX
            knobY = centerY
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(32, 36, 42)
        canvas.drawCircle(centerX, centerY, radius, paint)
        paint.color = Color.rgb(0, 128, 255)
        canvas.drawCircle(knobX, knobY, radius * 0.24f, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val centerX = width / 2f
        val centerY = height / 2f
        val radius = kotlin.math.min(width, height) * 0.35f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            -> {
                val dx = ((event.x - centerX) / radius).coerceIn(-1f, 1f)
                val dy = ((event.y - centerY) / radius).coerceIn(-1f, 1f)
                knobX = centerX + dx * radius
                knobY = centerY + dy * radius
                onInput(DriveInput(forward = -dy, turn = dx))
                invalidate()
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> {
                knobX = centerX
                knobY = centerY
                onInput(DriveInput(0f, 0f))
                invalidate()
            }
        }
        return true
    }
}
