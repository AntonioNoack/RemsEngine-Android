package org.lwjgl.openal;

import static org.lwjgl.openal.EXTDisconnect.ALC_CONNECTED;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

@SuppressWarnings("unused")
public class AL {

    private static final long devicePointer = 1 << 16;
    private static final ALCCapabilities capabilities = new ALCCapabilities();

    public static ALCCapabilities createCapabilities(long device) {
        return capabilities;
    }

    public static ALCapabilities createCapabilities(ALCCapabilities capabilities) {
        return capabilities;
    }

    public static long alcOpenDevice(ByteBuffer nameOrNull) {
        return devicePointer;
    }

    public static long alcCreateContext(long device, IntBuffer attributesOrNull) {
        return device; // ^^
    }

    public static boolean alcMakeContextCurrent(long context) {
        // returns true on success
        return true;
    }

    public static void alcDestroyContext(long context) {
    }

    public static boolean alcCloseDevice(long device) {
        return true;
    }

    public static int alGetError() {
        return 0;
    }

    // device, ALC_CONNECTED, answer
    @SuppressWarnings("SwitchStatementWithTooFewBranches")
    public static void alcGetIntegerv(long device, int type, int[] answer) {
        switch (type) {
            case ALC_CONNECTED:
                answer[0] = 1;
                break;
            default:
                throw new RuntimeException("Unknown OpenAL type " + type);
        }
    }

    public static void alDistanceModel(int model) {
    }

    public static void alListener3f(int key, float x, float y, float z) {
    }

    public static void alListenerfv(int key, float[] data) {
    }

    public static void alSourcei(int a, int b, int c) {
    }

    public static void alSourcef(int a, int b, float value) {
    }

    public static void alSource3f(int a, int b, float x, float y, float z) {
    }

    public static void alBufferData(int a, int b, ShortBuffer data, int format) {
    }

    public static void alSourcePlay(int source) {
    }

    public static void alSourcePause(int source) {
    }

    public static void alSourceStop(int source) {
    }

    public static int alGetSourcei(int a, int b) {
        return -1;
    }

    public static void alSourceQueueBuffers(int a, int b) {
    }

    private static int nextBuffer = 1;

    public static int alGenBuffers() {
        return nextBuffer++;
    }

    private static int nextSource = 1;

    public static int alGenSources() {
        return nextSource++;
    }

}
