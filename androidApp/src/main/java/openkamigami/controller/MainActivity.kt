package openkamigami.controller

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.view.HapticFeedbackConstants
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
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
import openkamigami.transport.RobotEvent

class MainActivity : Activity(), CoroutineScope by MainScope() {
    private lateinit var transport: AndroidRobotTransport
    private lateinit var session: SmokeTestSession
    private lateinit var logView: TextView
    private lateinit var battleView: TextView
    private lateinit var toneGenerator: ToneGenerator
    private var discovered: RobotAdvertisement? = null
    private var eventJob: Job? = null
    private var battleStatusJob: Job? = null
    private val driveLimiter = DriveCommandLimiter()
    private var attackPressed = false
    private var shieldInputPressed = false
    private var shieldActiveUntil = 0L
    private var shieldReadyAt = 0L
    private var lastAttackAt = 0L
    private var lastInfraredHitId = -1
    private var lastInfraredHitAt = 0L
    private var nextInfraredId = 1
    private var lastGamepadDeviceId: Int? = null
    private var shotsFired = 0
    private var hitsTaken = 0
    private var blocks = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        transport = AndroidRobotTransport(this)
        session = SmokeTestSession(transport)
        setContentView(buildView())
        updateBattleView()
        requestNeededPermissions()
        eventJob = launch {
            transport.events.collect(::handleRobotEvent)
        }
        battleStatusJob = launch {
            while (true) {
                updateBattleView()
                kotlinx.coroutines.delay(250)
            }
        }
    }

    override fun onDestroy() {
        // This cleanup must outlive cancellation of the Activity's scope.
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            try {
                session.stopAndDisconnect()
            } finally {
                cancel()
            }
        }
        eventJob?.cancel()
        battleStatusJob?.cancel()
        toneGenerator.release()
        cancel()
        super.onDestroy()
    }

    override fun onPause() {
        coroutineContext.cancelChildren()
        sendStopDrive()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (eventJob?.isActive != true) eventJob = launch { transport.events.collect(::handleRobotEvent) }
        if (battleStatusJob?.isActive != true) battleStatusJob = launch {
            while (true) {
                updateBattleView()
                kotlinx.coroutines.delay(250)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::transport.isInitialized) sendStopDrive()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_MOVE &&
            event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
        ) {
            lastGamepadDeviceId = event.deviceId
            sendDriveInput(
                DriveInput(
                    forward = -event.centeredAxis(MotionEvent.AXIS_Y),
                    turn = event.centeredAxis(MotionEvent.AXIS_X),
                ),
            )
            setAttackPressed(
                event.triggerPressed(MotionEvent.AXIS_RTRIGGER) ||
                    event.triggerPressed(MotionEvent.AXIS_GAS),
            )
            setShieldPressed(
                event.triggerPressed(MotionEvent.AXIS_LTRIGGER) ||
                    event.triggerPressed(MotionEvent.AXIS_BRAKE),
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
        lastGamepadDeviceId = event.deviceId
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_A,
            -> {
                setAttackPressed(pressed)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_B,
            -> {
                setShieldPressed(pressed)
                return true
            }
        }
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

    private fun handleRobotEvent(event: RobotEvent) {
        when (event) {
            is RobotEvent.InfraredReceived -> handleInfraredHit(event)
            else -> appendLog(event.toString())
        }
    }

    private fun handleInfraredHit(event: RobotEvent.InfraredReceived) {
        val infrared = event.infrared
        if (infrared.command != ATTACK_IR_COMMAND) return
        val now = System.currentTimeMillis()
        if (infrared.id == lastInfraredHitId && now - lastInfraredHitAt < HIT_DEDUPE_WINDOW_MS) return
        lastInfraredHitId = infrared.id
        lastInfraredHitAt = now
        if (now < shieldActiveUntil) {
            blocks += 1
            playShieldSound()
            updateBattleView()
            appendLog("Shield blocked hit from ${infrared.direction.toInfraredDirectionLabel()}")
            return
        }
        hitsTaken += 1
        playHitSound()
        updateBattleView()
        rumbleLastGamepad()
        appendLog("Hit from ${infrared.direction.toInfraredDirectionLabel()}")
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
        val battleControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = "Shoot"
                setOnClickListener { setAttackPressed(true); setAttackPressed(false) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity).apply {
                text = "Shield"
                setOnClickListener { setShieldPressed(true); setShieldPressed(false) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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
        battleView = TextView(this).apply {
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
        root.addView(battleControls)
        root.addView(battleView)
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
            val result = try {
                withTimeoutOrNull(10_000) { transport.scan().first() }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                appendLog("Cannot scan: ${error.message}. Check Bluetooth and app permissions.")
                requestNeededPermissions()
                return@launch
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

    private fun setAttackPressed(pressed: Boolean) {
        val now = System.currentTimeMillis()
        val cooldownReady = now - lastAttackAt >= ATTACK_COOLDOWN_MS
        if (pressed && (!attackPressed || cooldownReady)) {
            lastAttackAt = now
            sendAttack()
        }
        attackPressed = pressed
    }

    private fun setShieldPressed(pressed: Boolean) {
        val now = System.currentTimeMillis()
        if (pressed && !shieldInputPressed && now >= shieldReadyAt) {
            shieldActiveUntil = now + SHIELD_ACTIVE_MS
            shieldReadyAt = shieldActiveUntil + SHIELD_RECHARGE_MS
            playShieldSound()
            appendLog("Shield active")
            updateBattleView()
        }
        shieldInputPressed = pressed
    }

    private fun sendAttack() {
        val packet = KamigamiProtocol.infrared(nextInfraredId, ATTACK_IR_COMMAND)
        nextInfraredId = if (nextInfraredId >= 255) 1 else nextInfraredId + 1
        launch {
            runCatching {
                repeat(2) { repeatIndex ->
                    transport.writeCommand(packet)
                    if (repeatIndex == 0) {
                        kotlinx.coroutines.delay(40)
                    }
                }
            }.onSuccess {
                shotsFired += 1
                playShootSound()
                updateBattleView()
                appendLog("Attack sent")
            }.onFailure {
                appendLog("Attack failed: ${it.message}")
            }
        }
    }

    private fun updateBattleView() {
        if (!::battleView.isInitialized) return
        val now = System.currentTimeMillis()
        runOnUiThread {
            battleView.text = "Battle: shots=$shotsFired hits taken=$hitsTaken blocks=$blocks shield=${shieldLabel(now)}"
        }
    }

    private fun shieldLabel(nowMs: Long): String =
        when {
            shieldActiveUntil > nowMs -> "active ${((shieldActiveUntil - nowMs) / 1000f).format1()}s"
            shieldReadyAt > nowMs -> "charging ${((shieldReadyAt - nowMs) / 1000f).format1()}s"
            else -> "ready"
        }

    private fun playShootSound() {
        toneGenerator.startTone(ToneGenerator.TONE_DTMF_1, 80)
    }

    private fun playHitSound() {
        toneGenerator.startTone(ToneGenerator.TONE_PROP_NACK, 180)
    }

    private fun playShieldSound() {
        toneGenerator.startTone(ToneGenerator.TONE_PROP_ACK, 120)
    }

    private fun sendStopDrive() {
        val packet = driveLimiter.forceStopPacket(System.currentTimeMillis())
        launch {
            runCatching {
                transport.writeCommand(packet)
            }
        }
    }

    private fun rumbleLastGamepad() {
        val vibrator = lastGamepadDeviceId
            ?.let(InputDevice::getDevice)
            ?.vibrator
            ?.takeIf { it.hasVibrator() }
        if (vibrator != null) {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(350, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(350)
            }
        } else {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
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

    private fun MotionEvent.triggerPressed(axis: Int): Boolean =
        getAxisValue(axis).coerceIn(0f, 1f) > TRIGGER_THRESHOLD
}

private fun Int.toInfraredDirectionLabel(): String =
    when (this) {
        1 -> "front"
        2 -> "back"
        -1 -> "any"
        else -> "direction $this"
    }

private fun Float.format1(): String =
    "%.1f".format(this)

private const val ATTACK_IR_COMMAND = 3
private const val ATTACK_COOLDOWN_MS = 1_000L
private const val SHIELD_ACTIVE_MS = 3_000L
private const val SHIELD_RECHARGE_MS = 10_000L
private const val HIT_DEDUPE_WINDOW_MS = 3_000L
private const val TRIGGER_THRESHOLD = 0.55f

private class DrivePadView(context: android.content.Context) : View(context) {
    var onInput: (DriveInput) -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var knobX = 0f
    private var knobY = 0f

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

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
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                invalidate()
            }
        }
        return true
    }
}
