package openkamigami.controller

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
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
import android.content.res.Configuration
import android.view.WindowInsetsController
import android.view.WindowInsets
import android.widget.LinearLayout
import android.view.ViewGroup
import android.widget.Button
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
import openkamigami.session.LightShowSession
import openkamigami.session.RobotHandle
import openkamigami.session.SmokeTestSession
import openkamigami.transport.AndroidRobotTransport
import openkamigami.transport.RobotAdvertisement
import openkamigami.transport.RobotTransport
import openkamigami.transport.RobotEvent

open class MainActivity : Activity(), CoroutineScope by MainScope() {
    private lateinit var transport: RobotTransport
    private lateinit var session: SmokeTestSession
    private lateinit var root: View
    private lateinit var drivePad: DrivePadView
    private lateinit var scanButton: Button
    private lateinit var connectButton: Button
    private lateinit var stopButton: Button
    private lateinit var shieldButton: Button
    private var connected = false
    private var busy = false
    private var stopping = false
    private var operationJob: Job? = null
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

    protected open fun createTransport(): RobotTransport = AndroidRobotTransport(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        transport = createTransport()
        session = SmokeTestSession(transport)
        setContentView(R.layout.controller)
        bindView()
        updateBattleView()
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
        drivePad.release()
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
        if (!hasFocus && ::transport.isInitialized) {
            if (::drivePad.isInitialized) drivePad.release()
            sendStopDrive()
        }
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
            is RobotEvent.Disconnected -> {
                connected = false
                drivePad.release()
                showStatus(R.string.disconnected, R.string.connection_lost)
                updateControls()
            }
            is RobotEvent.Failure -> {
                connected = false
                drivePad.release()
                showStatus(R.string.disconnected, R.string.control_error)
                updateControls()
                appendLog(event.message)
            }
            else -> Unit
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

    private fun bindView() {
        root = findViewById(R.id.controller_root)
        drivePad = findViewById(R.id.drive_pad)
        scanButton = findViewById(R.id.scan)
        connectButton = findViewById(R.id.connect)
        stopButton = findViewById(R.id.stop)
        shieldButton = findViewById(R.id.shield)
        // Apply bars and cutouts to the whole screen, including the fixed stop footer.
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        val light = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= 30) {
            val appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) appearance else 0, appearance)
        } else if (Build.VERSION.SDK_INT >= 27) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let {
                if (light) it or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else it and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
        }
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            findViewById<View>(R.id.tagline).visibility = View.GONE
            findViewById<View>(R.id.drive_hint).visibility = View.GONE
            findViewById<LinearLayout>(R.id.drive_body).orientation = LinearLayout.HORIZONTAL
            drivePad.layoutParams = LinearLayout.LayoutParams(0, (160 * resources.displayMetrics.density).toInt(), 1f)
            findViewById<View>(R.id.battle_panel).layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            findViewById<LinearLayout>(R.id.battle_actions).orientation = LinearLayout.VERTICAL
            for (id in listOf(R.id.shoot, R.id.shield)) {
                findViewById<View>(id).layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (8 * resources.displayMetrics.density).toInt()
                }
            }
        }
        root.requestApplyInsets()
        scanButton.setOnClickListener { scanWithPermissions() }
        connectButton.setOnClickListener { connectAndSetEyes() }
        stopButton.setOnClickListener { stopAndDisconnect() }
        findViewById<Button>(R.id.rainbow).setOnClickListener { runLightShow(rainbow = true) }
        findViewById<Button>(R.id.flash).setOnClickListener { runLightShow(rainbow = false) }
        findViewById<Button>(R.id.shoot).setOnClickListener { setAttackPressed(true); setAttackPressed(false) }
        shieldButton.setOnClickListener { setShieldPressed(true); setShieldPressed(false) }
        drivePad.onInput = ::sendDriveInput
        updateControls()
    }

    private fun showStatus(title: Int, hint: Int) {
        findViewById<TextView>(R.id.connection_status).setText(title)
        findViewById<TextView>(R.id.connection_hint).apply {
            setText(hint)
            visibility = if (connected && hint == R.string.connected_hint) View.GONE else View.VISIBLE
        }
    }

    private fun updateControls() {
        val ready = connected && !busy && !stopping
        scanButton.isEnabled = !connected && !busy && !stopping
        connectButton.isEnabled = discovered != null && !connected && !busy && !stopping
        stopButton.isEnabled = (connected || busy) && !stopping
        findViewById<View>(R.id.connection_actions).visibility = if (connected) View.GONE else View.VISIBLE
        stopButton.setText(if (stopping) R.string.stopping else R.string.stop_disconnect)
        if (!ready) drivePad.release()
        drivePad.isEnabled = ready
        drivePad.invalidate()
        for (id in listOf(R.id.shoot, R.id.shield, R.id.rainbow, R.id.flash)) {
            findViewById<View>(id).isEnabled = ready
        }
        updateBattleView()
    }

    private fun neededPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else add(Manifest.permission.ACCESS_FINE_LOCATION)
    }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun scanWithPermissions() {
        val permissions = neededPermissions()
        if (permissions.isEmpty()) scanForRobot() else {
            showStatus(R.string.disconnected, if (Build.VERSION.SDK_INT >= 31)
                R.string.permission_hint else R.string.location_permission_hint)
            requestPermissions(permissions.toTypedArray(), 100)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 100) return
        if (neededPermissions().isEmpty()) scanForRobot() else {
            showStatus(R.string.disconnected, if (Build.VERSION.SDK_INT >= 31)
                R.string.permission_denied else R.string.location_permission_denied)
        }
    }

    private fun scanForRobot() {
        if (busy || connected || stopping) return
        discovered = null
        busy = true
        findViewById<TextView>(R.id.robot_name).setText(R.string.find_robot)
        showStatus(R.string.scanning, R.string.scan_progress)
        updateControls()
        operationJob = launch {
            try {
                discovered = withTimeoutOrNull(10_000) { transport.scan().first() }
                findViewById<TextView>(R.id.robot_name).text = discovered?.name ?: getString(R.string.find_robot)
                showStatus(R.string.disconnected, if (discovered == null) R.string.no_robot else R.string.found_hint)
            } catch (error: kotlinx.coroutines.CancellationException) {
                showStatus(R.string.disconnected, R.string.scan_hint)
                throw error
            } catch (error: Exception) {
                appendLog("Scan failed: ${error.message}")
                showStatus(R.string.disconnected, R.string.scan_error)
            } finally {
                busy = false
                updateControls()
            }
        }
    }

    private fun connectAndSetEyes() {
        val robot = discovered ?: return
        if (busy || connected || stopping) return
        busy = true
        showStatus(R.string.connecting, R.string.scan_progress)
        updateControls()
        operationJob = launch {
            try {
                session.connectAndSetEyeColor(robot.id, EyeColor(0, 128, 255))
                connected = true
                showStatus(R.string.connected, R.string.connected_hint)
            } catch (error: kotlinx.coroutines.CancellationException) {
                showStatus(R.string.disconnected, R.string.connect_error)
                throw error
            } catch (error: Exception) {
                appendLog("Connection failed: ${error.message}")
                showStatus(R.string.disconnected, R.string.connect_error)
            } finally {
                busy = false
                updateControls()
            }
        }
    }

    private fun runLightShow(rainbow: Boolean) {
        val robot = discovered ?: return
        if (!connected || busy || stopping) return
        sendStopDrive()
        busy = true
        showStatus(R.string.connected, R.string.light_running)
        updateControls()
        operationJob = launch {
            try {
                val lights = LightShowSession(listOf(robot.handle()), ::appendLog)
                if (rainbow) lights.rainbow(repeatsPerColor = 3, periodMs = 2_000, reconnectAttempts = 1)
                else lights.flash(flashes = 5, intervalMs = 1_000, reconnectAttempts = 1)
                connected = true
                showStatus(R.string.connected, R.string.connected_hint)
            } catch (error: kotlinx.coroutines.CancellationException) {
                showStatus(if (connected) R.string.connected else R.string.disconnected,
                    if (connected) R.string.connected_hint else R.string.scan_hint)
                throw error
            } catch (error: Exception) {
                appendLog("Light effect failed: ${error.message}")
                showStatus(if (connected) R.string.connected else R.string.disconnected, R.string.light_error)
            } finally {
                busy = false
                updateControls()
            }
        }
    }

    private fun stopAndDisconnect() {
        if (stopping) return
        stopping = true
        drivePad.release()
        val pending = operationJob
        pending?.cancel()
        updateControls()
        launch {
            try {
                pending?.join()
                session.stopAndDisconnect()
                showStatus(R.string.disconnected, R.string.stopped)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                appendLog("Disconnect failed: ${error.message}")
                showStatus(R.string.disconnected, R.string.stop_error)
            } finally {
                connected = false
                discovered = null
                busy = false
                stopping = false
                findViewById<TextView>(R.id.robot_name).setText(R.string.find_robot)
                updateControls()
            }
        }
    }

    private fun sendDriveInput(input: DriveInput) {
        if (!connected || ((busy || stopping) && (input.forward != 0f || input.turn != 0f))) return
        val packet = driveLimiter.nextPacket(input, System.currentTimeMillis()) ?: return
        launch {
            runCatching {
                transport.writeCommand(packet)
            }.onFailure {
                appendLog("Drive failed: ${it.message}")
                connected = false
                showStatus(R.string.disconnected, R.string.control_error)
                updateControls()
            }
        }
    }

    private fun setAttackPressed(pressed: Boolean) {
        if (!connected || busy || stopping) { attackPressed = false; return }
        val now = System.currentTimeMillis()
        val cooldownReady = now - lastAttackAt >= ATTACK_COOLDOWN_MS
        if (pressed && (!attackPressed || cooldownReady)) {
            lastAttackAt = now
            sendAttack()
        }
        attackPressed = pressed
    }

    private fun setShieldPressed(pressed: Boolean) {
        if (!connected || busy || stopping) { shieldInputPressed = false; return }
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
                connected = false
                showStatus(R.string.disconnected, R.string.control_error)
                updateControls()
            }
        }
    }

    private fun updateBattleView() {
        if (!::root.isInitialized) return
        val now = System.currentTimeMillis()
        findViewById<TextView>(R.id.battle_counts).text = getString(R.string.battle_counts, shotsFired, hitsTaken, blocks)
        findViewById<TextView>(R.id.shield_status).text = when {
            shieldActiveUntil > now -> getString(R.string.shield_active, ((shieldActiveUntil - now) / 1000f).format1())
            shieldReadyAt > now -> getString(R.string.shield_charging, ((shieldReadyAt - now) / 1000f).format1())
            else -> getString(R.string.shield_ready)
        }
        shieldButton.isEnabled = connected && !busy && !stopping && now >= shieldReadyAt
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
        // Packet/debug details belong in Logcat, not in the driving interface.
        android.util.Log.d("OpenKamigami", message)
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
