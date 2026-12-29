package org.webrtc;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.view.Surface;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;

/**
 * The library's usual decoders, asked to hand out every picture at once.
 *
 * The H.264 decoder of a Pixel 10 (c2.google.avc.decoder) may otherwise decide after the first picture to hold back up to 18 of
 * them ("output.delay 18" in logcat) and then releases them in bunches. AndroidVideoDecoder throws away what comes before the last
 * one has been drawn, so of 30 pictures per second 10 to 12 were seen, on a perfect line. The library has no setting for this,
 * and the classes involved are private to its package; hence this file in org.webrtc.
 */
public final class LowLatencyVideoDecoderFactory extends DefaultVideoDecoderFactory {
    private static final String TAG = "LowLatencyDecoder";

    public LowLatencyVideoDecoderFactory(EglBase.Context egl) {
        super(new HardwareVideoDecoderFactory(egl) {
            @Override public VideoDecoder createDecoder(VideoCodecInfo info) {
                return prepared(super.createDecoder(info));
            }
        });
    }

    /** Any other decoder, or another version of the library, stays as it is. */
    static VideoDecoder prepared(VideoDecoder decoder) {
        if (Build.VERSION.SDK_INT < 30 || !(decoder instanceof AndroidVideoDecoder)) return decoder;
        try {
            Field field = AndroidVideoDecoder.class.getDeclaredField("mediaCodecWrapperFactory");
            field.setAccessible(true);
            MediaCodecWrapperFactory usual = (MediaCodecWrapperFactory) field.get(decoder);
            field.set(decoder, (MediaCodecWrapperFactory) name -> new Prompt(usual.createByCodecName(name)));
        } catch (ReflectiveOperationException | RuntimeException e) {
            Logging.w(TAG, "decoder stays as it is: " + e);
        }
        return decoder;
    }

    /** Passes everything on; only the format gets one more wish. A decoder that does not know it ignores it. */
    static final class Prompt implements MediaCodecWrapper {
        private final MediaCodecWrapper codec;

        Prompt(MediaCodecWrapper codec) { this.codec = codec; }

        @Override public void configure(MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
            if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            codec.configure(format, surface, crypto, flags);
        }

        @Override public void start() { codec.start(); }
        @Override public void flush() { codec.flush(); }
        @Override public void stop() { codec.stop(); }
        @Override public void release() { codec.release(); }
        @Override public int dequeueInputBuffer(long timeoutUs) { return codec.dequeueInputBuffer(timeoutUs); }
        @Override public void queueInputBuffer(int index, int offset, int size, long timeUs, int flags) { codec.queueInputBuffer(index, offset, size, timeUs, flags); }
        @Override public int dequeueOutputBuffer(MediaCodec.BufferInfo info, long timeoutUs) { return codec.dequeueOutputBuffer(info, timeoutUs); }
        @Override public void releaseOutputBuffer(int index, boolean render) { codec.releaseOutputBuffer(index, render); }
        @Override public MediaFormat getInputFormat() { return codec.getInputFormat(); }
        @Override public MediaFormat getOutputFormat() { return codec.getOutputFormat(); }
        @Override public MediaFormat getOutputFormat(int index) { return codec.getOutputFormat(index); }
        @Override public ByteBuffer getInputBuffer(int index) { return codec.getInputBuffer(index); }
        @Override public ByteBuffer getOutputBuffer(int index) { return codec.getOutputBuffer(index); }
        @Override public Surface createInputSurface() { return codec.createInputSurface(); }
        @Override public void setParameters(Bundle params) { codec.setParameters(params); }
        @Override public MediaCodecInfo getCodecInfo() { return codec.getCodecInfo(); }
    }
}
