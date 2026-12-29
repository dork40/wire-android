package net.dork40.wire.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.view.TextureView
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.ThreadUtils
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch

/**
 * Shows the pictures of a watched share, each one stretched over the whole view; the view has their shape.
 *
 * WebRTC's own SurfaceViewRenderer changes the size of its surface with the size of the pictures. The surface has its
 * new size at once, but what it shows was still drawn for the old one, so the picture sat small in the corner or was
 * cut off until two more had come: a second or longer on a bad line, which is just when the sender changes the size.
 * A TextureView stretches whatever was drawn last over itself, so there is no such moment, also when the phone turns.
 */
@SuppressLint("ViewConstructor") // only made in code
class ShareVideoView(context: Context, egl: EglBase.Context, private val onShape: (Float) -> Unit) :
    TextureView(context), VideoSink, TextureView.SurfaceTextureListener {
    private val renderer = EglRenderer("share")
    private var shape = 0f
    private val lock = Any()
    /** Set when the view got another size since the last picture. Guarded by [lock], so none is used once it is gone. */
    private var resized: SurfaceTexture? = null

    init {
        renderer.init(egl, EglBase.CONFIG_PLAIN, Drawer())
        surfaceTextureListener = this
    }

    override fun onFrame(frame: VideoFrame) {
        val now = frame.rotatedWidth.toFloat() / frame.rotatedHeight
        if (now != shape) { shape = now; post { onShape(now) } }
        // The old EGL surface would draw once more with the old size into a buffer of the new one. Not done before there
        // is a picture: until then the last one stays, and it is only stretched while its buffer is still there.
        synchronized(lock) { resized?.let { resized = null; renderer.releaseEglSurface {}; renderer.createEglSurface(it) } }
        renderer.onFrame(frame)
    }

    fun release() = renderer.release()

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = renderer.createEglSurface(texture)

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { synchronized(lock) { resized = texture } }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        synchronized(lock) { resized = null }
        val done = CountDownLatch(1)
        renderer.releaseEglSurface { done.countDown() }
        ThreadUtils.awaitUninterruptibly(done)
        return true
    }

    /**
     * Never waits for the screen: a picture that was not shown yet is replaced by the newer one. Otherwise drawing
     * stops while the app is in the background, and closing would wait for a drawing that waits for the closing thread.
     */
    private class Drawer : GlRectDrawer() {
        private fun free() { EGL14.eglSwapInterval(EGL14.eglGetCurrentDisplay(), 0) }
        override fun drawOes(id: Int, m: FloatArray?, w: Int, h: Int, x: Int, y: Int, vw: Int, vh: Int) { free(); super.drawOes(id, m, w, h, x, y, vw, vh) }
        override fun drawRgb(id: Int, m: FloatArray?, w: Int, h: Int, x: Int, y: Int, vw: Int, vh: Int) { free(); super.drawRgb(id, m, w, h, x, y, vw, vh) }
        override fun drawYuv(id: IntArray?, m: FloatArray?, w: Int, h: Int, x: Int, y: Int, vw: Int, vh: Int) { free(); super.drawYuv(id, m, w, h, x, y, vw, vh) }
    }
}
