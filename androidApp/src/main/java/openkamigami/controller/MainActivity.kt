package openkamigami.controller

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
        launch { session.stopAndDisconnect() }
        eventJob?.cancel()
        cancel()
        super.onDestroy()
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

    private fun RobotAdvertisement.handle(): RobotHandle =
        RobotHandle(id, "${name ?: "robot"}:${id.value.substringAfterLast(':')}", transport)

    private fun appendLog(message: String) {
        runOnUiThread {
            logView.append("$message\n")
        }
    }
}
