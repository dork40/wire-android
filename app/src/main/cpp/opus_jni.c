// The few libopus calls a voice call needs. Always 48 kHz mono, 20 ms (960 samples).
#include <jni.h>
#include <opus.h>
#include <stdint.h>

#define FRAME 960
#define MOST 1500
#define JNI(type, name) JNIEXPORT type JNICALL Java_net_dork40_wire_voice_Opus_##name

JNI(jlong, encoder)(JNIEnv *env, jobject self, jint complexity) {
    int error = 0;
    OpusEncoder *e = opus_encoder_create(48000, 1, OPUS_APPLICATION_VOIP, &error);
    if (error != OPUS_OK || !e) return 0;
    opus_encoder_ctl(e, OPUS_SET_COMPLEXITY(complexity));
    opus_encoder_ctl(e, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_encoder_ctl(e, OPUS_SET_INBAND_FEC(1));
    opus_encoder_ctl(e, OPUS_SET_DTX(1));
    return (jlong)(intptr_t)e;
}

JNI(void, tune)(JNIEnv *env, jobject self, jlong encoder, jint bitrate, jint loss) {
    OpusEncoder *e = (OpusEncoder *)(intptr_t)encoder;
    opus_encoder_ctl(e, OPUS_SET_BITRATE(bitrate));
    opus_encoder_ctl(e, OPUS_SET_PACKET_LOSS_PERC(loss));
}

JNI(jbyteArray, encode)(JNIEnv *env, jobject self, jlong encoder, jshortArray sound) {
    if ((*env)->GetArrayLength(env, sound) != FRAME) return NULL;
    jshort pcm[FRAME];
    unsigned char data[MOST];
    (*env)->GetShortArrayRegion(env, sound, 0, FRAME, pcm);
    opus_int32 size = opus_encode((OpusEncoder *)(intptr_t)encoder, pcm, FRAME, data, MOST);
    if (size < 0) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, size);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, size, (const jbyte *)data);
    return out;
}

JNI(void, freeEncoder)(JNIEnv *env, jobject self, jlong encoder) { opus_encoder_destroy((OpusEncoder *)(intptr_t)encoder); }

JNI(jlong, decoder)(JNIEnv *env, jobject self) {
    int error = 0;
    OpusDecoder *d = opus_decoder_create(48000, 1, &error);
    return error == OPUS_OK ? (jlong)(intptr_t)d : 0;
}

// Without data a missing packet is concealed; with repair the packet's copy of the one before it is used.
JNI(jint, decode)(JNIEnv *env, jobject self, jlong decoder, jbyteArray packet, jboolean repair, jshortArray out) {
    if ((*env)->GetArrayLength(env, out) != FRAME) return OPUS_BAD_ARG;
    unsigned char data[8192];
    jint size = packet ? (*env)->GetArrayLength(env, packet) : 0;
    if (size > (jint)sizeof data) return OPUS_BAD_ARG;
    if (size) (*env)->GetByteArrayRegion(env, packet, 0, size, (jbyte *)data);
    opus_int16 pcm[FRAME];
    int count = opus_decode((OpusDecoder *)(intptr_t)decoder, size ? data : NULL, size, pcm, FRAME, repair ? 1 : 0);
    if (count == FRAME) (*env)->SetShortArrayRegion(env, out, 0, FRAME, pcm);
    return count;
}

JNI(void, freeDecoder)(JNIEnv *env, jobject self, jlong decoder) { opus_decoder_destroy((OpusDecoder *)(intptr_t)decoder); }
