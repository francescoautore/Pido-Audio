package it.frenk.audioordine;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import org.tensorflow.lite.Interpreter;
import java.io.File;
import java.io.IOException;
import android.content.res.AssetFileDescriptor;
import java.io.FileInputStream;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class AudioClassifier implements AutoCloseable {
    private static final int MODEL_RATE = 16000;
    private static final int WINDOW = 15600;
    private final Interpreter model;

    AudioClassifier(Context context) throws IOException {
        try (AssetFileDescriptor asset = context.getAssets().openFd("yamnet.tflite");
             FileInputStream input = new FileInputStream(asset.getFileDescriptor())) {
            ByteBuffer buffer = input.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    asset.getStartOffset(), asset.getDeclaredLength());
            model = new Interpreter(buffer, new Interpreter.Options().setNumThreads(2));
        }
    }

    static MediaFormat selectAudio(MediaExtractor extractor) throws IOException {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                extractor.selectTrack(i);
                return format;
            }
        }
        throw new IOException("Traccia audio assente");
    }

    Result analyze(File file, long durationMs) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            MediaFormat format = selectAudio(extractor);
            int windowCount = durationMs < 3500 ? 1 : durationMs < 12000 ? 3 : 7;
            long lastStart = Math.max(0, durationMs - 1150) * 1000;
            AudioDecision decision = new AudioDecision();
            for (int i = 0; i < windowCount; i++) {
                long time = windowCount == 1 ? 0 : lastStart * (2 * i + 1) / (2 * windowCount);
                try {
                    Samples samples = decode(extractor, format, time);
                    if (samples.length < 2400 || samples.rms() < .001) continue;
                    float[][] output = new float[1][521];
                    model.run(samples.values, output);
                    decision.add(output[0]);
                } catch (IOException | RuntimeException ignored) {
                    // A later window may decode even when this seek fails.
                }
            }
            return new Result(decision.music(), decision.uncertain());
        } finally {
            extractor.release();
        }
    }

    private Samples decode(MediaExtractor extractor, MediaFormat format, long timeUs) throws IOException {
        extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        MediaCodec codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            Samples samples = new Samples();
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            boolean inputEnded = false;
            long deadline = android.os.SystemClock.elapsedRealtime() + 2300;
            while (samples.length < WINDOW && android.os.SystemClock.elapsedRealtime() < deadline) {
                if (!inputEnded) {
                    int input = codec.dequeueInputBuffer(3000);
                    if (input >= 0) {
                        ByteBuffer data = codec.getInputBuffer(input);
                        int size = extractor.readSampleData(data, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        } else {
                            codec.queueInputBuffer(input, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int output = codec.dequeueOutputBuffer(info, 3000);
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat decoded = codec.getOutputFormat();
                    channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    sampleRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = decoded.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                }
                if (output < 0) continue;
                if (info.size > 0) {
                    ByteBuffer pcm = codec.getOutputBuffer(output).order(ByteOrder.LITTLE_ENDIAN);
                    pcm.position(info.offset);
                    pcm.limit(info.offset + info.size);
                    samples.add(pcm, channels, sampleRate, encoding, timeUs - info.presentationTimeUs);
                }
                codec.releaseOutputBuffer(output, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            return samples;
        } finally {
            codec.release();
        }
    }

    @Override public void close() {
        model.close();
    }

    static final class Result {
        final boolean music;
        final boolean uncertain;

        Result(boolean music, boolean uncertain) {
            this.music = music;
            this.uncertain = uncertain;
        }
    }

    private static final class Samples {
        final float[] values = new float[WINDOW];
        int length;
        int phase;
        float sum;
        int count;
        double energy;

        void add(ByteBuffer pcm, int channels, int rate, int encoding, long skipUs) throws IOException {
            int bytes;
            switch (encoding) {
                case AudioFormat.ENCODING_PCM_8BIT: bytes = 1; break;
                case AudioFormat.ENCODING_PCM_16BIT: bytes = 2; break;
                case AudioFormat.ENCODING_PCM_FLOAT:
                case AudioFormat.ENCODING_PCM_32BIT: bytes = 4; break;
                case AudioFormat.ENCODING_PCM_24BIT_PACKED: bytes = 3; break;
                default: throw new IOException("Formato PCM non riconosciuto");
            }
            int frame = channels * bytes;
            if (frame <= 0 || rate <= 0) return;
            long skip = Math.min(pcm.remaining() / frame, Math.max(0, skipUs) * rate / 1000000);
            pcm.position(pcm.position() + (int) skip * frame);
            while (pcm.remaining() >= frame && length < WINDOW) {
                float mono = 0;
                for (int i = 0; i < channels; i++) {
                    switch (encoding) {
                        case AudioFormat.ENCODING_PCM_8BIT: mono += ((pcm.get() & 255) - 128) / 128f; break;
                        case AudioFormat.ENCODING_PCM_FLOAT: mono += pcm.getFloat(); break;
                        case AudioFormat.ENCODING_PCM_32BIT: mono += pcm.getInt() / 2147483648f; break;
                        case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                            mono += ((pcm.get() & 255) | ((pcm.get() & 255) << 8) | (pcm.get() << 16)) / 8388608f;
                            break;
                        default: mono += pcm.getShort() / 32768f;
                    }
                }
                mono = Math.max(-1, Math.min(1, mono / channels));
                sum += mono;
                count++;
                phase += MODEL_RATE;
                while (phase >= rate && length < WINDOW) {
                    float sample = count == 0 ? mono : sum / count;
                    values[length++] = sample;
                    energy += sample * sample;
                    phase -= rate;
                    sum = 0;
                    count = 0;
                }
            }
        }

        double rms() {
            return Math.sqrt(energy / Math.max(1, length));
        }
    }
}
