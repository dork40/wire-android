package org.webrtc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.junit.Test;

/** The field that is replaced belongs to the library. An update that renames it would bring the stutter back without a word. */
public class LowLatencyVideoDecoderFactoryTest {
    @Test public void theLibraryStillHasTheFieldThatIsReplaced() throws Exception {
        Field field = AndroidVideoDecoder.class.getDeclaredField("mediaCodecWrapperFactory");
        assertEquals(MediaCodecWrapperFactory.class, field.getType());
        assertFalse(Modifier.isStatic(field.getModifiers()));
    }
}
