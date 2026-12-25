package net.dork40.wire

import android.content.Context
import android.net.Uri

/**
 * wire's own sounds, as files in res/raw. Null: there is none yet, the phone's sounds are used and Settings does not offer a choice.
 * To add one: put the file in res/raw and write R.raw.its_name here.
 */
object Sounds {
    val ring: Int? = null
    val message: Int? = null
    val any get() = ring != null || message != null
    fun uri(ctx: Context, sound: Int): Uri = Uri.parse("android.resource://${ctx.packageName}/$sound")
}
