package net.dork40.wire

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import net.dork40.wire.ui.C
import net.dork40.wire.ui.CallBar
import net.dork40.wire.ui.CallScreen
import net.dork40.wire.ui.ChatScreen
import net.dork40.wire.ui.HomeScreen
import net.dork40.wire.ui.SettingsScreen
import net.dork40.wire.ui.ShareScreen
import net.dork40.wire.ui.WelcomeScreen
import net.dork40.wire.voice.Calls

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf("home")
    /** Where the call screen goes back to. */
    private var before = "home"

    /** What to do once the microphone may be used. */
    private var withMic: (() -> Unit)? = null
    /** "Answer" on the notification: waits until the app is on screen, Android gives no microphone before that. */
    private var answer: String? = null
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val then = withMic; withMic = null
        if (ok) {
            // The hang-up button lives in a notification. Asked once, together with the first call.
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            then?.invoke()
        } else Wire.notice = "A voice call needs the microphone, so there is no call. You can allow it in Android: Settings, Apps, wire, Permissions."
    }

    private fun mic(then: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { then(); return }
        withMic = then; askMic.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("screen")?.let { screen = it }
        Wire.init(this)
        Notify.channels(this)
        if (Wire.store.secureScreen) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (Wire.me != null) Wire.goOnline()
        if (savedInstanceState == null) handle(intent)
        setContent {
            Column(Modifier.fillMaxSize().background(C.bg).safeDrawingPadding()) {
                val s = screen
                if (Wire.me != null && s != "call") CallBar({ if (s != "call") before = s; screen = "call" }, { name -> mic { Calls.answer(name) } })
                Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    Wire.me == null -> WelcomeScreen()
                    s.startsWith("chat:") -> {
                        val key = s.removePrefix("chat:")
                        BackHandler { screen = "home" }
                        ChatScreen(Wire.chatFor(key), { screen = "home" }, { screen = "share:$key" }, { chat -> mic { Calls.start(chat) } })
                    }
                    s.startsWith("share:") -> {
                        val back = "chat:" + s.removePrefix("share:")
                        // Back minimizes (the stream keeps playing small over the chat, so you can share your
                        // own screen at the same time); Close ends it.
                        BackHandler { screen = back }
                        ShareScreen(minimize = { screen = back }, close = { ShareSession.stop(); screen = back })
                    }
                    s == "call" -> {
                        BackHandler { screen = before }
                        CallScreen({ screen = before }, { name -> mic { Calls.answer(name) } })
                    }
                    s == "settings" -> { BackHandler { screen = "home" }; SettingsScreen { screen = "home" } }
                    else -> HomeScreen({ screen = "chat:$it" }, { screen = "settings" })
                }
                }
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("screen", screen) }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    private fun handle(intent: Intent?) {
        intent?.getStringExtra("chat")?.let { screen = "chat:$it" }
        if (intent?.getBooleanExtra("call", false) == true && Calls.view.active && screen != "call") { before = screen; screen = "call" }
        if (intent?.getStringExtra("token") == Notify.answerToken) answer = intent.getStringExtra("answer")
    }

    override fun onStart() {
        super.onStart()
        Wire.foreground = true
        if (Wire.me != null) {
            Wire.goOnline()
            Calls.visible()
            runCatching { Wire.send(org.json.JSONObject().put("type", "friends_list")) }
            if (Build.VERSION.SDK_INT >= 33 && Wire.store.stayOnline &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        answer?.let { name -> answer = null; mic { Calls.answer(name.lowercase()) } }
    }

    override fun onStop() {
        super.onStop()
        Wire.foreground = false
        if (Wire.me != null) Calls.visible()
    }
}
