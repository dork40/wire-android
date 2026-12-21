package net.dork40.wire.proto

/** Capture size for a phone screen share; mirrors desktop `/share --quality auto|manual`. */
object ShareQuality {
    data class Plan(val name: String, val width: Int, val height: Int, val fps: Int, val auto: Boolean)

    /** auto: long side up to 1920 (WebRTC then scales down under load); manual: long side 1280, 30 fps.
     *  Never upscales, keeps the short side >= 240 and both sides even (hardware encoders). */
    fun plan(quality: String, screenW: Int, screenH: Int): Plan {
        val auto = quality != "manual"
        val long = maxOf(screenW, screenH)
        val scale = minOf(1f, (if (auto) 1920f else 1280f) / long)
        var w = (screenW * scale).toInt() and 1.inv(); var h = (screenH * scale).toInt() and 1.inv()
        if (minOf(w, h) < 240) { val k = 240f / minOf(w, h); w = ((w * k).toInt() + 1) and 1.inv(); h = ((h * k).toInt() + 1) and 1.inv() }
        return Plan(if (auto) "auto" else "manual", w, h, 30, auto)
    }
}
