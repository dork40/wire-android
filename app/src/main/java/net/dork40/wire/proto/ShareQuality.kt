package net.dork40.wire.proto

/** Capture size for a phone screen share; mirrors desktop `/share --quality auto|manual`. */
object ShareQuality {
    const val CELLULAR_MAX_BPS = 2_500_000
    const val WIFI_MAX_BPS = 8_000_000

    data class Plan(val name: String, val width: Int, val height: Int, val fps: Int, val auto: Boolean, val maxBitrate: Int? = null) {
        val startBitrate get() = if (maxBitrate == null) 4_000_000 else 800_000
    }

    /** auto: long side up to 1920 (WebRTC then scales down under load); manual: long side 1280, 30 fps.
     *  Never upscales, keeps the short side >= 240 and both sides even (hardware encoders). */
    fun plan(quality: String, screenW: Int, screenH: Int, cellular: Boolean = false): Plan {
        val auto = quality != "manual"
        val long = maxOf(screenW, screenH)
        val scale = minOf(1f, (if (auto && !cellular) 1920f else 1280f) / long)
        var w = (screenW * scale).toInt() and 1.inv(); var h = (screenH * scale).toInt() and 1.inv()
        if (minOf(w, h) < 240) { val k = 240f / minOf(w, h); w = ((w * k).toInt() + 1) and 1.inv(); h = ((h * k).toInt() + 1) and 1.inv() }
        // Phone uplinks are often 1-2 Mbps: start small there instead of drowning the link and dropping to 2 fps.
        return Plan(if (auto) "auto" else "manual", w, h, if (auto && cellular) 24 else 30, auto, if (cellular) CELLULAR_MAX_BPS else null)
    }
}
