package net.dork40.wire.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Where a call is heard. */
enum class Output(val label: String) { EARPIECE("Phone"), SPEAKER("Speaker"), WIRED("Headphones"), BLUETOOTH("Bluetooth") }

object Outputs {
    fun of(type: Int): Output? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> Output.EARPIECE
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Output.SPEAKER
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> Output.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* BLE_HEADSET, API 31 */, 23 /* HEARING_AID, API 28 */ -> Output.BLUETOOTH
        else -> null
    }

    /** Where it rings, whatever else is there. */
    fun <T> loudspeaker(outputs: List<T>, type: (T) -> Int): T? = outputs.firstOrNull { type(it) == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    /** What the user picked as long as it is there, else what is worn, else the ear. */
    fun choose(there: Set<Output>, wish: Output?): Output? =
        wish?.takeIf { it in there } ?: listOf(Output.BLUETOOTH, Output.WIRED, Output.EARPIECE, Output.SPEAKER).firstOrNull { it in there }

    /** What the Speaker button does: on is the loudspeaker, off is whatever the call would use by itself without it. */
    fun speaker(there: Set<Output>, on: Boolean): Output? = if (on) Output.SPEAKER.takeIf { it in there } else choose(there - Output.SPEAKER, null)

    /**
     * A normal phone call silences ours; a ringing phone does not yet. [mode] is AudioManager.mode,
     * [focusLost] says that another app wants the sound for a while (an assistant, another call).
     */
    fun hold(mode: Int, focusLost: Boolean): Boolean =
        mode == AudioManager.MODE_IN_CALL || (focusLost && mode != AudioManager.MODE_RINGTONE)
}
