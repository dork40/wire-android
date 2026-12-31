package net.dork40.wire.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.dork40.wire.Wire
import net.dork40.wire.voice.CallView
import net.dork40.wire.voice.Calls
import net.dork40.wire.voice.Output
import net.dork40.wire.voice.Phase

@Composable
private fun callClock(v: CallView): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(v.startedAt) { while (true) { now = SystemClock.elapsedRealtime(); delay(1000 - (now - (v.startedAt ?: 0)) % 1000) } }
    return maxOf(now, v.startedAt ?: 0)
}

private fun title(v: CallView) = v.group ?: v.people.joinToString { it.name }

/** Ends or refuses a call: outlined in the app's red. */
@Composable
private fun EndBtn(label: String, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Btn(label, modifier.clearAndSetSemantics { contentDescription = description; role = Role.Button; onClick { onClick(); true } }, danger = true, onClick = onClick)

/** Above every screen: who calls, and the running call. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallBar(open: () -> Unit, answer: (String) -> Unit) {
    val v = Calls.view
    for (key in v.incoming) IncomingRow(key, v.active, answer)
    if (!v.active && v.ended == null) return
    val state = v.state(callClock(v)) + if (v.silenced) " · no microphone" else ""
    FlowRow(Modifier.fillMaxWidth().background(C.surface).then(if (v.active) Modifier.clickable(onClickLabel = "Open the call", onClick = open) else Modifier)
        .padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).align(Alignment.CenterVertically).padding(vertical = if (v.active) 2.dp else 6.dp)) {
            if (v.active) Text(title(v), style = T.body.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(state, style = T.small.copy(color = if (v.active && v.people.any { it.phase == Phase.TALKING }) C.green else C.muted),
                modifier = if (v.startedAt == null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
        }
        if (v.active) {
            if (v.startedAt != null) MuteBtn(v)
            if (v.hasSpeaker) SpeakerBtn(v)
            EndBtn("Hang up", "Hang up")
            { Calls.hangUp() }
        }
    }
    Hairline()
}

@Composable
private fun MuteBtn(v: CallView) = Btn(if (v.muted || v.deafened) "Unmute" else "Mute",
    Modifier.semantics { contentDescription = if (v.muted || v.deafened) "Unmute your microphone" else "Mute your microphone" }, primary = v.muted || v.deafened) { Calls.mute(!(v.muted || v.deafened)) }

@Composable
private fun SpeakerBtn(v: CallView) = Btn("Speaker", Modifier.semantics { contentDescription = if (v.onSpeaker) "Turn the loudspeaker off" else "Turn the loudspeaker on" },
    primary = v.onSpeaker) { Calls.speaker(!v.onSpeaker) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncomingRow(key: String, adding: Boolean, answer: (String) -> Unit) {
    val name = Wire.chats[Wire.dmKey(key)]?.title?.ifEmpty { null } ?: key
    FlowRow(Modifier.fillMaxWidth().background(C.raised).padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).align(Alignment.CenterVertically).padding(vertical = 2.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
            Text(name, style = T.body.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (adding) "wants to join your call" else "is calling you", style = T.small)
        }
        EndBtn("Decline", "Decline the call from $name") { Calls.decline(key) }
        Btn(if (adding) "Add" else "Answer", Modifier.semantics { contentDescription = if (adding) "Add $name to your call" else "Answer the call from $name" }, primary = true) { answer(key) }
    }
    Hairline()
}

/** The call on its own: everybody in it and all switches. */
@Composable
fun CallScreen(back: () -> Unit, answer: (String) -> Unit) {
    val v = Calls.view
    var sheet by remember { mutableStateOf(false) }
    LaunchedEffect(v.active, v.ended) { if (!v.active && v.ended == null) back() }
    val state = v.state(callClock(v))
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header("Voice call", "end-to-end encrypted", left = { Back(back) })
            Hairline()
            for (key in v.incoming) IncomingRow(key, v.active, answer)
            Notice()
            // The switches sit at the bottom; without room for everything (lying down, large text) it scrolls. Hang up always stays.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) { val room = maxHeight; Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = room), verticalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.padding(vertical = 18.dp)) {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    if (v.active) Text(title(v), style = T.title)
                    Text(state, style = T.body.copy(color = C.muted), modifier = if (v.startedAt == null || !v.active) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
                    if (v.silenced) Text("Your microphone gives no sound, so nobody hears you. Another app may be using it, or it is switched off in Android's quick settings.", style = T.small.copy(color = C.red), modifier = Modifier.padding(top = 6.dp))
                }
                if (v.people.size > 1 || v.group != null) {
                    SectionLabel("In this call")
                    for (p in v.people) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Dot(p.speaking); Spacer(Modifier.width(12.dp))
                        Text(p.name, style = T.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(when {
                            p.phase == Phase.CONNECTING -> "connecting…"
                            p.phase == Phase.CALLING || p.askedAgain -> "ringing…"
                            p.phase == Phase.RECONNECTING || p.interrupted -> "reconnecting…"
                            p.speaking -> "speaking"
                            else -> "connected"
                        }, style = T.small)
                    }
                }
            }
            if (v.active) Column {
                Hairline()
                val off = v.muted || v.deafened
                Switch("Microphone", if (off) "Off. Nobody hears you." else "On", !off) { Calls.mute(!off) }
                Switch("Sound", if (v.deafened) "Off. You hear nobody and nobody hears you." else "On", !v.deafened) { Calls.deafen(!v.deafened) }
                if (v.hasSpeaker) Switch("Speaker", if (v.onSpeaker) "On. The call comes out of the loudspeaker." else "Off. Listening on ${(v.output ?: Output.EARPIECE).label.lowercase()}.", v.onSpeaker) { Calls.speaker(!v.onSpeaker) }
                // With a headset there is more to choose from than on and off.
                if (v.outputs.size != 2) SettingRow("Listen on", v.output?.label ?: "Phone", { if (v.outputs.size > 1) Text("Change", style = T.small) },
                    if (v.outputs.size > 1) ({ sheet = true }) else null)
            }
            } }
            if (v.active) EndBtn("Hang up", "Hang up", Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) { Calls.hangUp() }
        }
        Sheet(sheet && v.outputs.size > 1, { sheet = false }) {
            v.outputs.forEachIndexed { i, o ->
                if (i > 0) Hairline(Modifier.padding(horizontal = 20.dp))
                SheetRow(o.label, if (o == v.output) "In use" else null) { Calls.choose(o); sheet = false }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun Switch(title: String, detail: String, on: Boolean, flip: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch, onClick = flip).padding(horizontal = 20.dp, vertical = 14.dp)
        .clearAndSetSemantics { contentDescription = title; stateDescription = detail; role = Role.Switch; onClick { flip(); true } }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = T.body); Text(detail, style = T.small) }
        Spacer(Modifier.width(16.dp))
        Toggle(on)
    }
