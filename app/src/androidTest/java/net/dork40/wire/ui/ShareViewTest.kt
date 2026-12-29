package net.dork40.wire.ui

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import net.dork40.wire.ShareSession
import net.dork40.wire.net.Rtc
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

/**
 * What is really on the screen while the size of a watched share changes. The sender changes it with the line, and on
 * a bad line the first picture of a new size can be the only one for a second or more, so every single one has to be
 * right. Needs a device or an emulator.
 */
class ShareViewTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private lateinit var source: VideoSource
    private lateinit var track: VideoTrack
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private val sizes = listOf(640 to 360, 960 to 540, 640 to 360, 1280 to 720, 960 to 540, 1280 to 720)

    @Before fun open() {
        Rtc.init(test.targetContext)
        source = Rtc.factory.createVideoSource(true)
        source.capturerObserver.onCapturerStarted(true)
        track = Rtc.factory.createVideoTrack("made-up", source)
        test.runOnMainSync { ShareSession.peer = "anna"; ShareSession.state = "Live"; ShareSession.id = "1"; ShareSession.track = track }
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        show(mini = false)
    }

    @After fun close() {
        activity.close()
        test.runOnMainSync { ShareSession.id = null; ShareSession.track = null }
    }

    private fun show(mini: Boolean) {
        activity.onActivity { it.setContent {
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
                if (mini) MiniShare("anna", {}) else ShareScreen({}, {})
            }
        } }
        SystemClock.sleep(700)
    }

    /** Four coloured quarters, so a cut or shifted picture shows as well as a small one. */
    private fun send(size: Pair<Int, Int>) {
        val (w, h) = size
        val b = JavaI420Buffer.allocate(w, h)
        for (y in 0 until h) for (x in 0 until w) b.dataY.put(y * b.strideY + x, 150.toByte())
        for (y in 0 until (h + 1) / 2) for (x in 0 until (w + 1) / 2) {
            b.dataU.put(y * b.strideU + x, (if (x * 4 < w) 60 else 190).toByte())
            b.dataV.put(y * b.strideV + x, (if (y * 4 < h) 60 else 190).toByte())
        }
        val frame = VideoFrame(b, 0, SystemClock.elapsedRealtimeNanos())
        source.capturerObserver.onFrameCaptured(frame)
        frame.release()
    }

    private fun picture(): View {
        fun find(v: View): View? = v.takeIf { it is VideoSink }
            ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        var found: View? = null
        activity.onActivity { found = find(it.window.decorView) }
        return found!!
    }

    /** Where the four quarters of the picture have to be on the screen, by the view, and what is there. */
    private fun quarters(): List<String> {
        val place = Rect()
        val r = picture()
        test.runOnMainSync { val at = IntArray(2); r.getLocationOnScreen(at); place.set(at[0], at[1], at[0] + r.width, at[1] + r.height) }
        val shot = test.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        val screen = Rect(0, 0, shot.width, shot.height)
        if (!screen.contains(place)) return listOf("picture at $place does not fit on the screen $screen")
        fun name(x: Float, y: Float): String {
            val c = shot.getPixel((place.left + place.width() * x).toInt(), (place.top + place.height() * y).toInt())
            val red = Color.red(c); val blue = Color.blue(c)
            return if (red + blue + Color.green(c) < 90) "black" else (if (blue > 150) "right" else "left") + (if (red > 150) " below" else " above")
        }
        return listOf(name(.06f, .2f), name(.44f, .44f), name(.56f, .44f), name(.97f, .2f), name(.06f, .97f), name(.44f, .56f), name(.56f, .56f), name(.97f, .97f))
    }

    private val right = listOf("left above", "left above", "right above", "right above", "left below", "left below", "right below", "right below")

    /** After one picture of each size, and nothing after it. */
    private fun everySizeFills(what: String) {
        send(1280 to 720); SystemClock.sleep(300); send(1280 to 720); SystemClock.sleep(300)
        val wrong = sizes.mapNotNull { size ->
            var pictures = 0
            var first: List<String>? = null
            do {
                send(size); pictures++; SystemClock.sleep(400)
                val seen = quarters()
                if (first == null) first = seen
            } while (seen != right && pictures < 6)
            Log.i("ShareViewTest", "$what, $size: right with picture $pictures; after the first: $first")
            if (first != right) "$size: right only with picture $pictures, before that $first" else null
        }
        assertEquals("$what\n" + wrong.joinToString("\n"), 0, wrong.size)
    }

    private fun turn(to: Int) { activity.onActivity { it.requestedOrientation = to }; SystemClock.sleep(1500) }

    @Test fun portrait() = everySizeFills("portrait")

    @Test fun landscape() { turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE); everySizeFills("landscape") }

    /** One picture, then the phone is turned both ways and no new picture comes. */
    @Test fun turnedWithoutANewPicture() {
        send(960 to 540); SystemClock.sleep(300); send(960 to 540); SystemClock.sleep(400)
        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE); val wide = quarters()
        send(960 to 540); SystemClock.sleep(400); val next = quarters()
        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT); val tall = quarters()
        assertEquals("landscape $wide, next picture $next\nportrait $tall", listOf(right, right, right), listOf(wide, next, tall))
    }

    /** A shared phone that is turned, or a shared window that gets another shape. */
    @Test fun otherShape() {
        val wrong = listOf(1280 to 720, 406 to 720, 960 to 540, 720 to 720, 1280 to 720).mapNotNull { size ->
            val seen = List(3) { send(size); SystemClock.sleep(600); quarters() }
            if (seen.any { it != right }) "$size: $seen" else null
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    /** Pictures keep coming at 30/s in changing sizes; meanwhile the app is left, turned, minimized and enlarged. */
    @Test fun leftTurnedAndMinimizedWhileItRuns() {
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        val pictures = Thread { var n = 0; while (!stop.get()) { send(sizes[n++ / 7 % sizes.size]); SystemClock.sleep(20) } }
        pictures.start()
        try {
            repeat(4) { round ->
                activity.moveToState(Lifecycle.State.CREATED); SystemClock.sleep(1200)
                activity.moveToState(Lifecycle.State.RESUMED); SystemClock.sleep(700)
                assertEquals("back in the app, round $round", right, quarters())
                turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE); assertEquals("landscape, round $round", right, quarters())
                show(mini = true); assertEquals("minimized, round $round", right, quarters())
                turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT); assertEquals("minimized upright, round $round", right, quarters())
                show(mini = false); assertEquals("large again, round $round", right, quarters())
            }
        } finally { stop.set(true); pictures.join() }
    }

    @Test fun minimized() { show(mini = true); everySizeFills("minimized") }
}
