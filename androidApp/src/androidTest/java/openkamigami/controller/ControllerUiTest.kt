package openkamigami.controller

import android.Manifest
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import openkamigami.control.DriveInput
import openkamigami.protocol.KamigamiProtocol
import openkamigami.transport.RobotEvent
import openkamigami.transport.RobotId
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ControllerUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Before fun prepare() {
        FakeControllerActivity.transport = FakeRobotTransport()
        val permissions = if (Build.VERSION.SDK_INT >= 31)
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, it) }
    }

    @Test fun disconnectedControlsAreSafeAndFooterSurvivesScrolling() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<Button>(R.id.scan).isEnabled)
                for (id in listOf(R.id.connect, R.id.drive_pad, R.id.shoot, R.id.shield, R.id.rainbow, R.id.flash, R.id.stop)) {
                    assertFalse("Control $id must require connection", activity.findViewById<View>(id).isEnabled)
                }
                val root = activity.findViewById<View>(R.id.controller_root)
                val scan = activity.findViewById<View>(R.id.scan)
                val stop = activity.findViewById<View>(R.id.stop)
                val scanBounds = Rect(); val stopBounds = Rect()
                assertTrue(scan.getGlobalVisibleRect(scanBounds))
                assertTrue(stop.getGlobalVisibleRect(stopBounds))
                assertTrue("Scan must clear status bar", scanBounds.top >= root.paddingTop)
                assertTrue("Stop must clear navigation", stopBounds.bottom <= root.height - root.paddingBottom)
                assertTrue("Touch target at least 48dp", stop.height >= 48 * activity.resources.displayMetrics.density)
                activity.findViewById<ScrollView>(R.id.controller_scroll).fullScroll(View.FOCUS_DOWN)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertTrue("Stop remains visible after content scroll", activity.findViewById<View>(R.id.stop).getGlobalVisibleRect(Rect()))
            }
            capture("disconnected")
            assertTrue(FakeControllerActivity.transport.commands.isEmpty())
        }
    }

    @Test fun scanConnectDriveReleaseAndDisconnectUseTheRealScreen() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { it.findViewById<Button>(R.id.scan).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals("Family robot", it.findViewById<TextView>(R.id.robot_name).text.toString())
                assertTrue(it.findViewById<Button>(R.id.connect).isEnabled)
                it.findViewById<Button>(R.id.connect).performClick()
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertEquals(activity.getString(R.string.connected), activity.findViewById<TextView>(R.id.connection_status).text.toString())
                val pad = activity.findViewById<DrivePadView>(R.id.drive_pad)
                assertTrue(pad.isEnabled)
                val cx = pad.width / 2f; val cy = pad.height / 2f
                touch(pad, MotionEvent.ACTION_DOWN, cx, cy)
                touch(pad, MotionEvent.ACTION_MOVE, cx, cy - pad.height * 0.25f)
                touch(pad, MotionEvent.ACTION_UP, cx, cy - pad.height * 0.25f)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                if (activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                    val body = activity.findViewById<View>(R.id.drive_body)
                    body.requestRectangleOnScreen(Rect(0, 0, body.width, body.height), true)
                }
            }
            instrumentation.waitForIdleSync()
            capture("connected")
            assertArrayEquals("Release must send stop", KamigamiProtocol.stopDrive(), FakeControllerActivity.transport.commands.last())
            scenario.onActivity { it.findViewById<Button>(R.id.stop).performClick() }
            instrumentation.waitForIdleSync()
            assertTrue(FakeControllerActivity.transport.disconnected)
            scenario.onActivity { assertFalse(it.findViewById<View>(R.id.drive_pad).isEnabled) }
        }
    }

    @Test fun cancellationAndFocusLossStopDrivingAndLinkLossDisablesControls() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { it.findViewById<Button>(R.id.scan).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { it.findViewById<Button>(R.id.connect).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val pad = activity.findViewById<DrivePadView>(R.id.drive_pad)
                val inputs = mutableListOf<DriveInput>()
                pad.onInput = { inputs += it }
                touch(pad, MotionEvent.ACTION_DOWN, pad.width / 2f, pad.height / 2f)
                touch(pad, MotionEvent.ACTION_MOVE, pad.width / 2f, pad.height * 0.25f)
                touch(pad, MotionEvent.ACTION_CANCEL, pad.width / 2f, pad.height * 0.25f)
                assertEquals(DriveInput(0f, 0f), inputs.last())
                activity.onWindowFocusChanged(false)
            }
            instrumentation.waitForIdleSync()
            assertArrayEquals(KamigamiProtocol.stopDrive(), FakeControllerActivity.transport.commands.last())
            FakeControllerActivity.transport.events.tryEmit(RobotEvent.Disconnected(RobotId("test-robot"), "test link loss"))
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<View>(R.id.drive_pad).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.shoot).isEnabled)
                assertTrue(activity.findViewById<Button>(R.id.scan).isEnabled)
            }
        }
    }

    @Test fun scanningCanBeStoppedWithoutConnecting() {
        FakeControllerActivity.transport.scanGate = CompletableDeferred()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { it.findViewById<Button>(R.id.scan).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertFalse(it.findViewById<Button>(R.id.scan).isEnabled)
                assertTrue(it.findViewById<Button>(R.id.stop).isEnabled)
                assertEquals(it.getString(R.string.scanning), it.findViewById<TextView>(R.id.connection_status).text.toString())
            }
            capture("scanning")
            scenario.onActivity { it.findViewById<Button>(R.id.stop).performClick() }
            instrumentation.waitForIdleSync()
            assertTrue(FakeControllerActivity.transport.disconnected)
            scenario.onActivity { assertTrue(it.findViewById<Button>(R.id.scan).isEnabled) }
        }
    }

    @Test fun scanFailureShowsRecoveryWithoutEnablingDrive() {
        FakeControllerActivity.transport.failScan = true
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { it.findViewById<Button>(R.id.scan).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(it.getString(R.string.scan_error), it.findViewById<TextView>(R.id.connection_hint).text.toString())
                assertTrue(it.findViewById<Button>(R.id.scan).isEnabled)
                assertFalse(it.findViewById<View>(R.id.drive_pad).isEnabled)
            }
            capture("scan-error")
        }
    }

    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        val prefix = InstrumentationRegistry.getArguments().getString("evidencePrefix", "phone")
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "ui-evidence").apply { mkdirs() }
        File(dir, "$prefix-$name.png").outputStream().use {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("screencap -p")).use { source -> source.copyTo(it) }
        }
    }

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
        try { view.onTouchEvent(event) } finally { event.recycle() }
    }
}
