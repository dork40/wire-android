package net.dork40.wire.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The whole look in one place: flat graphite, one warm off-white accent, 10dp corners. */
object C {
    val bg = Color(0xFF0E0E10)
    val surface = Color(0xFF17171A)
    val raised = Color(0xFF1E1E22)
    val mine = Color(0xFF2A2A2F)
    val line = Color(0xFF26262B)
    val text = Color(0xFFE9E7E2)
    val muted = Color(0xFF96959A)
    val faint = Color(0xFF5C5B61)
    val accent = Color(0xFFDAD6CE)
    val onAccent = Color(0xFF141416)
    val green = Color(0xFF8FBF8A)
    val red = Color(0xFFD9826F)
}

val R10 = RoundedCornerShape(10.dp)
val R8 = RoundedCornerShape(8.dp)
val Mono = FontFamily.Monospace

object T {
    val title = TextStyle(color = C.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val head = TextStyle(color = C.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
    val body = TextStyle(color = C.text, fontSize = 15.sp, lineHeight = 21.sp)
    val small = TextStyle(color = C.muted, fontSize = 13.sp, lineHeight = 18.sp)
    val tiny = TextStyle(color = C.muted, fontSize = 12.sp)
    val label = TextStyle(color = C.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp)
    val mono = TextStyle(color = C.text, fontSize = 14.sp, fontFamily = Mono, letterSpacing = 0.5.sp)
}

private val time12 = SimpleDateFormat("h:mm a", Locale.US)
private val day = SimpleDateFormat("MMM d", Locale.US)
fun clock(t: Long): String = time12.format(Date(t))
fun shortWhen(t: Long): String {
    if (t <= 0) return ""
    val now = Calendar.getInstance(); val then = Calendar.getInstance().apply { timeInMillis = t }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return clock(t)
    now.add(Calendar.DAY_OF_YEAR, -1)
    if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) return "Yesterday"
    return day.format(Date(t))
}
fun bytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> "${n / 1024} KB"
    n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / 1048576.0)
    else -> "%.2f GB".format(n / 1073741824.0)
}

fun Modifier.tap(onClick: () -> Unit): Modifier = this.clickable(interactionSource = null, indication = null, onClick = onClick)

@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(C.line))

/** What a finger can hit is 48dp, what is seen may be smaller: [look] is the visible part. */
@Composable
private fun Press(modifier: Modifier, look: Modifier, enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    Box(
        modifier.defaultMinSize(48.dp, 48.dp).clickable(touches, null, enabled, role = Role.Button, onClick = onClick).padding(vertical = 4.dp),
        propagateMinConstraints = true,
    ) { Box(Modifier.clip(R8).then(look).indication(touches, LocalIndication.current), contentAlignment = Alignment.Center) { content() } }
}

/** Bordered text button; primary is filled with the accent, [danger] ends something. [fill] is for a button over a picture. */
@Composable
fun Btn(label: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, danger: Boolean = false, fill: Color = Color.Transparent, onClick: () -> Unit) {
    val fg = when { !enabled -> C.faint; danger -> C.red; primary -> C.onAccent; else -> C.text }
    val look = if (primary && enabled) Modifier.background(C.accent) else Modifier.background(fill).border(1.dp, if (danger) C.red else C.line, R8)
    Press(modifier, look, enabled, onClick) {
        Text(label, style = T.body.copy(color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

/** Plain text action, used in headers. */
@Composable
fun Link(label: String, modifier: Modifier = Modifier, color: Color = C.muted, onClick: () -> Unit) = Press(modifier, Modifier, true, onClick) {
    Text(label, style = T.body.copy(color = color, fontSize = 14.sp), maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp))
}

/** The arrow in front of a title. It takes less room than a finger needs, so that the line below the title fits. */
@Composable
fun Back(onClick: () -> Unit) = Box(Modifier.width(40.dp).wrapContentWidth(Alignment.Start, unbounded = true)) {
    Box(Modifier.size(48.dp).clip(R8).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = "Back" }) {
        Canvas(Modifier.padding(start = 20.dp).size(8.dp, 14.dp).align(Alignment.CenterStart)) {
            val w = 1.8.dp.toPx()
            drawLine(C.text, Offset(size.width, 0f), Offset(0f, size.height / 2), w, StrokeCap.Round)
            drawLine(C.text, Offset(0f, size.height / 2), Offset(size.width, size.height), w, StrokeCap.Round)
        }
    }
}

@Composable
fun Dot(on: Boolean, size: Int = 7) = Box(Modifier.size(size.dp).clip(CircleShape).background(if (on) C.green else C.faint))

@Composable
fun StatusPill(text: String, on: Boolean, onClick: () -> Unit = {}) = Press(Modifier, Modifier, true, onClick) {
    Row(Modifier.border(1.dp, C.line, R8).padding(horizontal = 9.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(on, 6); Spacer(Modifier.width(6.dp)); Text(text, style = T.label, maxLines = 1)
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, password: Boolean = false,
    singleLine: Boolean = true, mono: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Default,
    onIme: () -> Unit = {},
) = BasicTextField(
    value, onChange, modifier.fillMaxWidth(), singleLine = singleLine, textStyle = (if (mono) T.mono else T.body), cursorBrush = SolidColor(C.accent),
    visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard, imeAction = imeAction),
    keyboardActions = KeyboardActions(onAny = { if (imeAction == ImeAction.Next) defaultKeyboardAction(ImeAction.Next) else onIme() }),
    // Inside the text field, so that a tap anywhere on the box puts the cursor there.
    decorationBox = { text ->
        Box(Modifier.clip(R10).background(C.surface).border(1.dp, C.line, R10).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, style = T.body.copy(color = C.muted))
            text()
        }
    },
)

/** A titled row with a one-line explanation, optional trailing control. */
@Composable
fun SettingRow(title: String, detail: String, trailing: @Composable (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = T.body)
            Text(detail, style = T.small)
        }
        if (trailing != null) { Spacer(Modifier.width(16.dp)); trailing() }
    }
}

/** A [SettingRow] that is on or off; the whole row can be tapped. */
@Composable
fun SwitchRow(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = T.body); Text(detail, style = T.small) }
        Spacer(Modifier.width(16.dp))
        Toggle(on)
    }

/** A small flat switch: track with a square-ish knob, no Material ripple bloat. The row around it takes the taps. */
@Composable
fun Toggle(on: Boolean) {
    Box(
        Modifier.size(40.dp, 22.dp).clip(RoundedCornerShape(6.dp)).background(if (on) C.accent else C.raised)
            .border(1.dp, if (on) C.accent else C.line, RoundedCornerShape(6.dp)).padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(16.dp).clip(RoundedCornerShape(4.dp)).background(if (on) C.onAccent else C.muted)) }
}

@Composable
fun SectionLabel(text: String) = Text(text, style = T.label, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 4.dp).semantics { heading() })

/** In-app bottom sheet: dimmed backdrop, surface card with top-only corners and a grab handle. */
@Composable
fun Sheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // Back closes the sheet; without this it leaves the screen under it, or the app on the home screen.
    BackHandler(enabled = visible, onBack = onDismiss)
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color(0x99000000)).tap(onDismiss))
    }
    AnimatedVisibility(visible, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)).background(C.surface)
                    .tap {}.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            ) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(C.line))
                }
                content()
            }
        }
    }
}

@Composable
fun SheetTitle(text: String) = Text(text, style = T.head, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).semantics { heading() })

@Composable
fun SheetRow(title: String, detail: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 13.dp), verticalArrangement = Arrangement.Center) {
        Text(title, style = T.body)
        if (detail != null) Text(detail, style = T.small)
    }
}

@Composable
fun Header(title: String, sub: String? = null, left: (@Composable () -> Unit)? = null, right: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (left != null) 0.dp else 20.dp, end = if (left != null) 6.dp else 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        left?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = if (left == null) T.title else T.head, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            if (sub != null) Text(sub, style = T.small.copy(fontSize = 12.sp, lineHeight = 16.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { right() }
    }
}
