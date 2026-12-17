
package org.lwjgl.openal;

import static org.lwjgl.openal.EXTDisconnect.ALC_CONNECTED;

import static java.lang.Float.isFinite;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

@SuppressWarnings("unused")
public class AL {

    private static final Logger LOGGER = LogManager.getLogger(AL.class);

    // ------------------------------------------------------------
    // Configuration
    // ------------------------------------------------------------

    private static final int SAMPLE_RATE = 44100;
    private static final int BLOCK_FRAMES = 256;
    private static final int GAIN_UPDATE_FRAMES = 64;

    private static final int AL_NO_ERROR = 0;
    private static final int AL_INVALID_NAME = 0xA001;
    private static final int AL_INVALID_ENUM = 0xA002;
    private static final int AL_INVALID_VALUE = 0xA003;
    private static final int AL_INVALID_OPERATION = 0xA004;

    private static final int AL_FORMAT_MONO16 = 0x1101;
    private static final int AL_FORMAT_STEREO16 = 0x1103;

    private static final int AL_POSITION = 0x1004;
    private static final int AL_PITCH = 0x1003;
    private static final int AL_LOOPING = 0x1007;
    private static final int AL_SOURCE_RELATIVE = 0x202;
    private static final int AL_BUFFER = 0x1009;
    private static final int AL_GAIN = 0x100A;
    private static final int AL_VELOCITY = 0x1006;
    private static final int AL_ORIENTATION = 0x100F;

    private static final int AL_SOURCE_STATE = 0x1010;
    private static final int AL_INITIAL = 0x1011;
    private static final int AL_PLAYING = 0x1012;
    private static final int AL_PAUSED = 0x1013;
    private static final int AL_STOPPED = 0x1014;

    private static final int AL_BUFFERS_QUEUED = 0x1015;
    private static final int AL_BUFFERS_PROCESSED = 0x1016;

    private static final int AL_REFERENCE_DISTANCE = 0x1020;
    private static final int AL_ROLLOFF_FACTOR = 0x1021;
    private static final int AL_MAX_DISTANCE = 0x1023;

    private static final int AL_NONE = 0;
    private static final int AL_INVERSE_DISTANCE = 0xD001;
    private static final int AL_LINEAR_DISTANCE = 0xD003;
    private static final int AL_EXPONENT_DISTANCE = 0xD005;
    private static final int AL_INVERSE_DISTANCE_CLAMPED = 0xD002;
    private static final int AL_LINEAR_DISTANCE_CLAMPED = 0xD004;
    private static final int AL_EXPONENT_DISTANCE_CLAMPED = 0xD006;

    private static final long DEVICE_POINTER = 1L << 16;

    private static final ALCCapabilities CAPABILITIES =
            new ALCCapabilities();

    private static final Object lock = new Object();

    private static int error = AL_NO_ERROR;

    private static final Map<Integer, Buffer> buffers =
            new HashMap<>();

    private static final Map<Integer, Source> sources =
            new HashMap<>();

    private static int nextBuffer = 1;
    private static int nextSource = 1;

    private static int distanceModel = AL_INVERSE_DISTANCE;

    private static float listenerX;
    private static float listenerY;
    private static float listenerZ;

    // ------------------------------------------------------------
    // Internal data
    // ------------------------------------------------------------

    private static final class Buffer {
        short[] samples;
        int channels;
        int sampleRate;
    }

    private static final class Source {
        // Buffers still waiting to play.
        final ArrayDeque<Integer> queue = new ArrayDeque<>();

        // Buffers that finished playing but haven't been unqueued.
        final ArrayDeque<Integer> processed = new ArrayDeque<>();

        // Non-zero means this is a static-buffer source.
        int staticBuffer;

        int state = AL_INITIAL;

        double cursor;

        float x, y, z;

        float gain = 1f;
        float pitch = 1f;

        float referenceDistance = 1f;
        float maxDistance = Float.MAX_VALUE;
        float rolloff = 1f;

        float currentGain = 1f;

        boolean looping;
        boolean staticProcessed;
        boolean relative;
    }

    // ------------------------------------------------------------
    // Audio output
    // ------------------------------------------------------------

    private static volatile AudioTrack audioTrack;
    private static volatile boolean mixerRunning;

    private static Thread mixerThread;

    // The mixer thread exclusively owns these arrays.
    private static final float[] mix =
            new float[BLOCK_FRAMES * 2];

    private static final short[] output =
            new short[BLOCK_FRAMES * 2];

    // ------------------------------------------------------------
    // ALC
    // ------------------------------------------------------------

    public static ALCCapabilities createCapabilities(long device) {
        return CAPABILITIES;
    }

    public static ALCapabilities createCapabilities(
            ALCCapabilities capabilities) {
        return capabilities;
    }

    public static long alcOpenDevice(
            java.nio.ByteBuffer nameOrNull) {
        return DEVICE_POINTER;
    }

    public static long alcCreateContext(
            long device, IntBuffer attributesOrNull) {
        return device == DEVICE_POINTER ? device : 0;
    }

    public static boolean alcMakeContextCurrent(long context) {
        return context == 0 || context == DEVICE_POINTER;
    }

    public static void alcDestroyContext(long context) {
    }

    public static boolean alcCloseDevice(long device) {
        if (device != DEVICE_POINTER)
            return false;

        shutdownAudio();
        return true;
    }

    public static void alcGetIntegerv(long device, int type, int[] answer) {

        if (answer == null || answer.length == 0)
            return;

        if (type == ALC_CONNECTED) {
            answer[0] = 1;
        } else {
            LOGGER.warn("alcGetIntegerv: unsupported ALC parameter");
            throw new IllegalArgumentException(
                    "alcGetIntegerv: unsupported ALC parameter");
        }
    }

    // ------------------------------------------------------------
    // Errors
    // ------------------------------------------------------------

    private static void setError(int value, String message) {
        LOGGER.warn(message);
        if (error == AL_NO_ERROR)
            error = value;
    }

    public static int alGetError() {
        synchronized (lock) {
            int result = error;
            error = AL_NO_ERROR;
            return result;
        }
    }

    // ------------------------------------------------------------
    // Distance and listener
    // ------------------------------------------------------------

    public static void alDistanceModel(int model) {
        synchronized (lock) {
            if (model != AL_NONE &&
                    model != AL_LINEAR_DISTANCE &&
                    model != AL_INVERSE_DISTANCE &&
                    model != AL_EXPONENT_DISTANCE &&
                    model != AL_LINEAR_DISTANCE_CLAMPED &&
                    model != AL_INVERSE_DISTANCE_CLAMPED &&
                    model != AL_EXPONENT_DISTANCE_CLAMPED) {

                setError(AL_INVALID_ENUM, "alDistanceModel received an unsupported distance model.");
                return;
            }

            distanceModel = model;
        }
    }

    public static void alListener3f(
            int key, float x, float y, float z) {

        if (key == AL_VELOCITY) {
            LOGGER.warn("Doppler effect is not supported (listener)");
            return;
        }

        synchronized (lock) {

            if (key != AL_POSITION) {
                setError(AL_INVALID_ENUM, "alListener3f only supports AL_POSITION for listener vector properties.");
                return;
            }

            if (!isFinite(x) || !isFinite(y) || !isFinite(z)) {
                setError(AL_INVALID_VALUE, "alListener3f requires finite x, y, and z coordinates.");
                return;
            }

            listenerX = x;
            listenerY = y;
            listenerZ = z;
        }
    }

    public static void alListenerfv(int key, float[] data) {
        synchronized (lock) {
            if (key != AL_ORIENTATION) {
                setError(AL_INVALID_ENUM, "alListenerfv only supports AL_ORIENTATION for listener float-array properties.");
                return;
            }

            if (data == null || data.length < 6) {
                setError(AL_INVALID_VALUE, "alListenerfv requires an array containing at least six orientation values.");
            }

            // Orientation is intentionally ignored.
            // Stereo sources are not spatialized.
        }
    }

    private static float attenuation(Source s) {
        if (distanceModel == AL_NONE || !s.relative)
            return 1f;

        float dx = s.x - listenerX;
        float dy = s.y - listenerY;
        float dz = s.z - listenerZ;

        float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);

        float ref = s.referenceDistance;
        float max = s.maxDistance;

        distance = clamp(distance, ref, max);

        if (distanceModel == AL_LINEAR_DISTANCE ||
                distanceModel == AL_LINEAR_DISTANCE_CLAMPED) {
            if (max <= ref)
                return distance <= ref ? 1f : 0f;

            float value = 1f - s.rolloff * (distance - ref) / (max - ref);
            return clamp(value, 0f, 1f);
        }

        return ref / (ref + s.rolloff * (distance - ref));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    // ------------------------------------------------------------
    // Buffers
    // ------------------------------------------------------------

    public static int alGenBuffers() {
        synchronized (lock) {
            int id = nextBuffer++;
            buffers.put(id, new Buffer());
            return id;
        }
    }

    public static void alGenBuffers(IntBuffer ids) {
        if (ids == null) {
            synchronized (lock) {
                setError(AL_INVALID_VALUE, "alGenBuffers requires a non-null IntBuffer for the generated buffer IDs.");
            }
            return;
        }

        while (ids.hasRemaining())
            ids.put(alGenBuffers());
    }

    public static void alDeleteBuffers(int id) {
        synchronized (lock) {
            if (!buffers.containsKey(id)) {
                setError(AL_INVALID_NAME, "alDeleteBuffers cannot delete a buffer ID that has not been generated.");
                return;
            }

            if (isBufferAttached(id)) {
                setError(AL_INVALID_OPERATION, "alDeleteBuffers cannot delete a buffer that is attached to a source.");
                return;
            }

            buffers.remove(id);
        }
    }

    public static void alDeleteBuffers(IntBuffer ids) {
        if (ids == null) {
            synchronized (lock) {
                setError(AL_INVALID_VALUE, "alDeleteBuffers requires a non-null IntBuffer containing buffer IDs.");
            }
            return;
        }

        synchronized (lock) {
            IntBuffer copy = ids.duplicate();

            while (copy.hasRemaining()) {
                int id = copy.get();

                if (!buffers.containsKey(id)) {
                    setError(AL_INVALID_NAME, "alDeleteBuffers encountered an ID that does not refer to an existing buffer.");
                    continue;
                }

                if (isBufferAttached(id)) {
                    setError(AL_INVALID_OPERATION, "alDeleteBuffers skipped a buffer because it is still attached to a source.");
                    continue;
                }

                buffers.remove(id);
            }
        }
    }

    private static boolean isBufferAttached(int id) {
        for (Source s : sources.values()) {
            if (s.staticBuffer == id ||
                    s.queue.contains(id) ||
                    s.processed.contains(id)) {
                return true;
            }
        }

        return false;
    }

    public static void alBufferData(int id, int format, ShortBuffer data, int frequency) {
        synchronized (lock) {
            Buffer b = buffers.get(id);

            if (b == null) {
                setError(AL_INVALID_NAME, "alBufferData cannot upload data because the specified buffer does not exist.");
                return;
            }

            if (isBufferAttached(id)) {
                setError(AL_INVALID_OPERATION, "alBufferData cannot replace the data of a buffer that is attached to a source.");
                return;
            }

            if (data == null) {
                setError(AL_INVALID_VALUE, "alBufferData requires a non-null ShortBuffer containing PCM samples.");
                return;
            }

            if (frequency <= 0) {
                setError(AL_INVALID_VALUE, "alBufferData requires a sample frequency greater than zero.");
                return;
            }

            int channels;
            if (format == AL_FORMAT_MONO16) {
                channels = 1;
            } else if (format == AL_FORMAT_STEREO16) {
                channels = 2;
            } else {
                setError(AL_INVALID_ENUM, "alBufferData supports only mono 16-bit and stereo 16-bit PCM formats.");
                return;
            }

            ShortBuffer copy = data.duplicate();

            if (copy.remaining() == 0 ||
                    copy.remaining() % channels != 0) {
                setError(AL_INVALID_VALUE, "alBufferData requires at least one complete PCM frame; stereo data must contain pairs of samples.");
                return;
            }

            short[] samples = new short[copy.remaining()];
            copy.get(samples);

            b.samples = samples;
            b.channels = channels;
            b.sampleRate = frequency;
        }
    }

    // ------------------------------------------------------------
    // Sources
    // ------------------------------------------------------------

    public static int alGenSources() {
        synchronized (lock) {
            int id = nextSource++;
            sources.put(id, new Source());
            return id;
        }
    }

    public static void alGenSources(IntBuffer ids) {
        if (ids == null) {
            synchronized (lock) {
                setError(AL_INVALID_VALUE, "alGenSources requires a non-null IntBuffer for the generated source IDs.");
            }
            return;
        }

        while (ids.hasRemaining())
            ids.put(alGenSources());
    }

    public static void alDeleteSources(int id) {
        synchronized (lock) {
            Source s = sources.remove(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alDeleteSources cannot delete a source ID that has not been generated.");
                return;
            }

            s.state = AL_STOPPED;
            s.queue.clear();
            s.processed.clear();
            s.staticBuffer = 0;
        }
    }

    public static void alDeleteSources(IntBuffer ids) {
        if (ids == null) {
            synchronized (lock) {
                setError(AL_INVALID_VALUE, "alDeleteSources requires a non-null IntBuffer containing source IDs.");
            }
            return;
        }

        synchronized (lock) {
            IntBuffer copy = ids.duplicate();

            while (copy.hasRemaining()) {
                int id = copy.get();
                Source s = sources.remove(id);

                if (s == null) {
                    setError(AL_INVALID_NAME, "alDeleteSources encountered an ID that does not refer to an existing source.");
                    continue;
                }

                s.state = AL_STOPPED;
                s.queue.clear();
                s.processed.clear();
                s.staticBuffer = 0;
            }
        }
    }

    public static void alSourcei(int id, int key, int value) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourcei cannot modify a source that does not exist.");
                return;
            }

            switch (key) {
                case AL_LOOPING:
                    s.looping = value != 0;
                    break;

                case AL_SOURCE_RELATIVE:
                    s.relative = value != 0;
                    break;

                case AL_BUFFER:
                    if (s.state == AL_PLAYING ||
                            s.state == AL_PAUSED) {
                        setError(AL_INVALID_OPERATION, "alSourcei cannot assign or replace AL_BUFFER while the source is playing or paused.");
                        return;
                    }

                    if (value != 0 && !buffers.containsKey(value)) {
                        setError(AL_INVALID_NAME, "alSourcei cannot attach the requested buffer because that buffer does not exist.");
                        return;
                    }

                    s.staticBuffer = value;
                    s.queue.clear();
                    s.processed.clear();
                    s.cursor = 0;
                    s.staticProcessed = false;
                    s.currentGain = s.gain;
                    s.state = AL_INITIAL;
                    break;

                default:
                    setError(AL_INVALID_ENUM, "alSourcei received an unsupported source integer property; supported properties are AL_LOOPING and AL_BUFFER.");
            }
        }
    }

    public static void alSourcef(int id, int key, float value) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourcef cannot modify a source that does not exist.");
                return;
            }

            if (!isFinite(value)) {
                setError(AL_INVALID_VALUE, "alSourcef requires a finite floating-point value.");
                return;
            }

            switch (key) {
                case AL_GAIN:
                    if (value < 0f) {
                        setError(AL_INVALID_VALUE, "alSourcef requires AL_GAIN to be zero or greater.");
                        return;
                    }
                    s.gain = value;
                    break;

                case AL_PITCH:
                    if (value <= 0f) {
                        setError(AL_INVALID_VALUE, "alSourcef requires AL_PITCH to be greater than zero.");
                        return;
                    }
                    s.pitch = value;
                    break;

                case AL_REFERENCE_DISTANCE:
                    if (value <= 0f) {
                        setError(AL_INVALID_VALUE, "alSourcef requires AL_REFERENCE_DISTANCE to be greater than zero.");
                        return;
                    }
                    s.referenceDistance = value;
                    if (s.maxDistance < value)
                        s.maxDistance = value;
                    break;

                case AL_MAX_DISTANCE:
                    if (value <= 0f) {
                        setError(AL_INVALID_VALUE, "alSourcef requires AL_MAX_DISTANCE to be greater than zero.");
                        return;
                    }
                    s.maxDistance = Math.max(value, s.referenceDistance);
                    break;

                case AL_ROLLOFF_FACTOR:
                    if (value < 0f) {
                        setError(AL_INVALID_VALUE, "alSourcef requires AL_ROLLOFF_FACTOR to be zero or greater.");
                        return;
                    }
                    s.rolloff = value;
                    break;

                default:
                    setError(AL_INVALID_ENUM, "alSourcef received an unsupported source float property; supported properties are AL_GAIN, AL_PITCH, AL_REFERENCE_DISTANCE, AL_MAX_DISTANCE, and AL_ROLLOFF_FACTOR.");
            }
        }
    }

    public static void alSource3f(
            int id, int key, float x, float y, float z) {

        if (key == AL_VELOCITY) {
            LOGGER.warn("Doppler effect is not supported (source)");
            return;
        }

        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSource3f cannot modify a source that does not exist.");
                return;
            }

            if (key != AL_POSITION) {
                setError(AL_INVALID_ENUM, "alSource3f only supports AL_POSITION for source vector properties.");
                return;
            }

            if (!isFinite(x) || !isFinite(y) || !isFinite(z)) {
                setError(AL_INVALID_VALUE, "alSource3f requires finite x, y, and z coordinates.");
                return;
            }

            s.x = x;
            s.y = y;
            s.z = z;
        }
    }

    // ------------------------------------------------------------
    // Buffer queues
    // ------------------------------------------------------------

    public static void alSourceQueueBuffers(int source, int buffer) {
        synchronized (lock) {
            Source s = sources.get(source);

            if (s == null || !buffers.containsKey(buffer)) {
                setError(AL_INVALID_NAME, "alSourceQueueBuffers requires both an existing source and an existing buffer.");
                return;
            }

            if (s.staticBuffer != 0) {
                setError(AL_INVALID_OPERATION, "alSourceQueueBuffers cannot queue streaming buffers on a source that already has a static AL_BUFFER attached.");
                return;
            }

            s.queue.addLast(buffer);
        }
    }

    public static void alSourceQueueBuffers(
            int source, IntBuffer bufferIds) {

        if (bufferIds == null) {
            synchronized (lock) {
                setError(AL_INVALID_VALUE, "alSourceQueueBuffers requires a non-null IntBuffer containing buffer IDs.");
            }
            return;
        }

        synchronized (lock) {
            Source s = sources.get(source);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourceQueueBuffers cannot queue buffers because the specified source does not exist.");
                return;
            }

            if (s.staticBuffer != 0) {
                setError(AL_INVALID_OPERATION, "alSourceQueueBuffers cannot queue streaming buffers while a static AL_BUFFER is attached to the source.");
                return;
            }

            IntBuffer copy = bufferIds.duplicate();

            while (copy.hasRemaining()) {
                if (!buffers.containsKey(copy.get())) {
                    setError(AL_INVALID_NAME, "alSourceQueueBuffers found a buffer ID that does not refer to an existing buffer; no buffers were queued.");
                    return;
                }
            }

            copy = bufferIds.duplicate();

            while (copy.hasRemaining())
                s.queue.addLast(copy.get());
        }
    }

    public static int alSourceUnqueueBuffers(int source) {
        synchronized (lock) {
            Source s = sources.get(source);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourceUnqueueBuffers cannot unqueue buffers from a source that does not exist.");
                return 0;
            }

            if (s.staticBuffer != 0 || s.processed.isEmpty()) {
                setError(AL_INVALID_VALUE, "alSourceUnqueueBuffers requires a streaming source with at least one processed buffer; static buffers cannot be unqueued.");
                return 0;
            }

            return s.processed.removeFirst();
        }
    }

    public static void alSourceUnqueueBuffers(int source, IntBuffer bufferIds) {

        if (bufferIds == null) {
            synchronized (lock) {
                setError(AL_INVALID_VALUE, "alSourceUnqueueBuffers cannot unqueue more buffers than the source has processed.");
            }
            return;
        }

        synchronized (lock) {
            Source s = sources.get(source);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourceUnqueueBuffers cannot unqueue buffers from a source that does not exist.");
                return;
            }

            if (s.staticBuffer != 0 ||
                    bufferIds.remaining() > s.processed.size()) {
                setError(AL_INVALID_VALUE, "alSourceUnqueueBuffers requested more processed buffers than are available, or the source uses a static buffer.");
                return;
            }

            while (bufferIds.hasRemaining())
                bufferIds.put(s.processed.removeFirst());
        }
    }

    // ------------------------------------------------------------
    // Playback state
    // ------------------------------------------------------------

    private static void rewindSource(Source s) {
        s.cursor = 0;

        if (s.staticBuffer != 0) {
            s.staticProcessed = false;
            return;
        }

        if (!s.processed.isEmpty()) {
            ArrayDeque<Integer> restored = new ArrayDeque<>(
                    s.processed.size() + s.queue.size());

            restored.addAll(s.processed);
            restored.addAll(s.queue);

            s.queue.clear();
            s.queue.addAll(restored);
            s.processed.clear();
        }
    }

    public static void alSourcePlay(int id) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourcePlay cannot start playback because the specified source does not exist.");
                return;
            }

            if (s.state == AL_STOPPED ||
                    s.state == AL_INITIAL) {
                rewindSource(s);
            }

            if (s.staticBuffer == 0 && s.queue.isEmpty())
                return;

            if (s.staticBuffer != 0 &&
                    !buffers.containsKey(s.staticBuffer)) {
                setError(AL_INVALID_NAME, "alSourcePlay cannot start playback because the source's attached static buffer no longer exists.");
                return;
            }

            s.state = AL_PLAYING;
            startAudio();
        }
    }

    public static void alSourcePause(int id) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourcePause cannot pause a source that does not exist.");
                return;
            }

            if (s.state == AL_PLAYING)
                s.state = AL_PAUSED;
        }
    }

    public static void alSourceStop(int id) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourceStop cannot stop a source that does not exist.");
                return;
            }

            if (s.staticBuffer != 0) {
                s.staticProcessed = true;
            } else {
                while (!s.queue.isEmpty())
                    s.processed.addLast(s.queue.removeFirst());
            }

            s.cursor = 0;
            s.state = AL_STOPPED;
        }
    }

    public static void alSourceRewind(int id) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alSourceRewind cannot rewind a source that does not exist.");
                return;
            }

            rewindSource(s);
            s.state = AL_INITIAL;
        }
    }

    public static int alGetSourcei(int id, int key) {
        synchronized (lock) {
            Source s = sources.get(id);

            if (s == null) {
                setError(AL_INVALID_NAME, "alGetSourcei cannot query a source that does not exist.");
                return 0;
            }

            switch (key) {
                case AL_SOURCE_STATE:
                    return s.state;

                case AL_BUFFERS_QUEUED:
                    return s.staticBuffer != 0
                            ? 1
                            : s.queue.size() + s.processed.size();

                case AL_BUFFERS_PROCESSED:
                    return s.staticBuffer != 0
                            ? (s.staticProcessed ? 1 : 0)
                            : s.processed.size();

                default:
                    setError(AL_INVALID_ENUM, "alGetSourcei received an unsupported query property; use AL_SOURCE_STATE, AL_BUFFERS_QUEUED, or AL_BUFFERS_PROCESSED.");
                    return 0;
            }
        }
    }

    // ------------------------------------------------------------
    // Mixer
    // ------------------------------------------------------------

    private static void mixBlock() {
        Arrays.fill(mix, 0f);

        for (Source s : sources.values()) {
            if (s.state != AL_PLAYING)
                continue;

            for (int base = 0;
                 base < BLOCK_FRAMES;
                 base += GAIN_UPDATE_FRAMES) {

                int count = Math.min(
                        GAIN_UPDATE_FRAMES,
                        BLOCK_FRAMES - base);

                float target = attenuation(s) * s.gain;

                float step = (target - s.currentGain) / count;

                for (int i = 0; i < count; i++) {
                    s.currentGain += step;

                    mixFrame(s, (base + i) * 2, s.currentGain);
                }
            }
        }

        for (int i = 0; i < output.length; i++) {
            float sample = mix[i];

            // Clamp instead of wrapping on mixed signals.
            sample = clamp(sample, -32768f, 32767f);

            output[i] = (short) sample;
        }
    }

    private static void mixFrame(
            Source s, int outputIndex, float gain) {

        Buffer b;

        if (s.staticBuffer != 0) {
            b = buffers.get(s.staticBuffer);

            if (b == null || b.samples == null) {
                s.state = AL_STOPPED;
                s.staticProcessed = true;
                return;
            }
        } else {
            // Advance through completed queued buffers.
            while (true) {
                Integer id = s.queue.peekFirst();

                if (id == null) {
                    s.state = AL_STOPPED;
                    return;
                }

                b = buffers.get(id);

                if (b == null || b.samples == null ||
                        b.channels == 0) {
                    s.processed.addLast(s.queue.removeFirst());
                    s.cursor = 0;
                    continue;
                }

                int frames = b.samples.length / b.channels;

                if (s.cursor < frames)
                    break;

                s.cursor -= frames;
                s.processed.addLast(s.queue.removeFirst());
            }
        }

        if (b.channels == 0 || b.samples.length == 0) {
            if (s.staticBuffer != 0) {
                s.state = AL_STOPPED;
                s.staticProcessed = true;
            } else {
                s.processed.addLast(s.queue.removeFirst());
                s.cursor = 0;
            }
            return;
        }

        int frames = b.samples.length / b.channels;

        if (s.cursor >= frames) {
            if (s.staticBuffer != 0 && s.looping) {
                s.cursor %= frames;
            } else if (s.staticBuffer != 0) {
                s.state = AL_STOPPED;
                s.staticProcessed = true;
                return;
            } else {
                return;
            }
        }

        int frame = (int) s.cursor;
        float fraction = (float) (s.cursor - frame);

        int next = Math.min(frame + 1, frames - 1);

        float left;
        float right;

        if (b.channels == 1) {
            float a = b.samples[frame];
            float c = b.samples[next];

            left = right = a + (c - a) * fraction;
        } else {
            int index = frame * 2;
            int nextIndex = next * 2;

            float l0 = b.samples[index];
            float r0 = b.samples[index + 1];

            float l1 = b.samples[nextIndex];
            float r1 = b.samples[nextIndex + 1];

            left = l0 + (l1 - l0) * fraction;
            right = r0 + (r1 - r0) * fraction;
        }

        mix[outputIndex] += left * gain;
        mix[outputIndex + 1] += right * gain;

        s.cursor += (double) b.sampleRate
                / SAMPLE_RATE * s.pitch;
    }

    // ------------------------------------------------------------
    // AudioTrack creation and recovery
    // ------------------------------------------------------------

    private static AudioTrack createAudioTrack() {
        int minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);

        if (minBuffer <= 0) {
            LOGGER.error("createAudioTrack: AudioTrack minimum buffer size is invalid");
            return null;
        }

        AudioTrack track = null;

        try {
            int bufferSize = Math.max(
                    minBuffer,
                    BLOCK_FRAMES * 4 * 4);

            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build())
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(bufferSize)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } else {
                //noinspection deprecation
                track = new AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSize,
                        AudioTrack.MODE_STREAM);
            }

            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                LOGGER.error("createAudioTrack: AudioTrack initialization failed");
                track.release();
                return null;
            }

            track.play();
            return track;

        } catch (RuntimeException e) {
            LOGGER.error("createAudioTrack: AudioTrack creation or start failed");
            if (track != null) {
                try {
                    track.release();
                } catch (RuntimeException ignored) {
                }
            }

            return null;
        }
    }

    private static void releaseTrack(AudioTrack track) {
        if (track == null)
            return;

        try {
            track.pause();
        } catch (RuntimeException ignored) {
        }

        try {
            track.flush();
        } catch (RuntimeException ignored) {
        }

        try {
            track.release();
        } catch (RuntimeException ignored) {
        }
    }

    private static void startAudio() {
        if (mixerRunning) return;

        AudioTrack track = createAudioTrack();

        if (track == null) {
            setError(AL_INVALID_OPERATION, "startAudio could not create an initialized Android AudioTrack; playback has not started.");
            return;
        }

        audioTrack = track;
        mixerRunning = true;

        mixerThread = new Thread(AL::mixLoop, "OpenAL-Mixer");
        mixerThread.setDaemon(true);
        mixerThread.start();
    }

    @SuppressWarnings("UnusedReturnValue")
    private static boolean recoverAudioTrack(AudioTrack oldTrack) {
        synchronized (lock) {
            if (!mixerRunning)
                return false;

            if (audioTrack != oldTrack)
                return audioTrack != null;

            audioTrack = null;
        }

        releaseTrack(oldTrack);

        while (mixerRunning) {
            AudioTrack replacement = createAudioTrack();

            if (replacement != null) {
                synchronized (lock) {
                    if (mixerRunning) {
                        audioTrack = replacement;
                        return true;
                    }
                }

                releaseTrack(replacement);
                return false;
            }

            sleepMixer(250);
        }

        return false;
    }

    private static void mixLoop() {
        while (mixerRunning) {
            AudioTrack track = audioTrack;

            if (track == null) {
                sleepMixer(100);
                continue;
            }

            synchronized (lock) {
                if (!mixerRunning)
                    break;

                mixBlock();
            }

            int offset = 0;

            while (offset < output.length && mixerRunning) {
                if (audioTrack != track)
                    break;

                int written;

                try {
                    written = track.write(output, offset, output.length - offset);
                } catch (RuntimeException e) {
                    LOGGER.error("mixLoop: AudioTrack.write failed");
                    written = -1;
                }

                if (written > 0) {
                    offset += written;
                    continue;
                }

                if (written < 0) {
                    recoverAudioTrack(track);
                    break;
                }

                // Avoid spinning if AudioTrack temporarily
                // cannot accept more samples.
                sleepMixer(5);
            }
        }
    }

    private static void sleepMixer(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
            // Shutdown/recovery is checked by the main loop.
        }
    }

    private static void shutdownAudio() {
        AudioTrack track;
        Thread thread;

        synchronized (lock) {
            mixerRunning = false;

            track = audioTrack;
            audioTrack = null;

            thread = mixerThread;
            mixerThread = null;
        }

        // Releasing the track unblocks a pending write.
        releaseTrack(track);

        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();

            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
