package com.renezander.voicekey;

import android.content.Context;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.AudioFormat;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class LocalSpeech {
    static final int SAMPLE_RATE = 16000;
    static final int MAX_SECONDS = 60;
    static final ExecutorService DECODER = Executors.newSingleThreadExecutor();
    private static SpeechModels.Model loadedModel;
    private static OfflineRecognizer recognizer;

    static void prepareForDictation(Context context) {
        Context app = context.getApplicationContext();
        DECODER.execute(() -> {
            DictationText.warmProofreading(app);
            try {
                warm(app);
            } catch (IOException | RuntimeException | LinkageError error) {
                // The transcription path retries setup and reports a failure if it persists.
                android.util.Log.w("VoiceKey", "Could not warm the offline model during recording", error);
            }
        });
    }

    // Only called on DECODER. Use file paths so JNI can map the encoder without an asset-sized copy.
    static void warm(Context context) throws IOException {
        SpeechModels.Model model = SpeechModels.active(context);
        if (model == null) throw new IOException("Download and select a speech model in VoiceKey");
        if (model.equals(loadedModel)) return;
        unload();
        OfflineRecognizerConfig config = new OfflineRecognizerConfig();
        config.setFeatConfig(new FeatureConfig(SAMPLE_RATE, 80, 0f));
        OfflineModelConfig models = config.getModelConfig();
        models.setNumThreads(4);
        models.setProvider("cpu");
        models.setTokens(model.file(context, "tokens.txt"));
        if (model.kind().equals("parakeet")) {
            models.setModelType("nemo_transducer");
            models.getTransducer().setEncoder(model.file(context, "encoder.int8.onnx"));
            models.getTransducer().setDecoder(model.file(context, "decoder.int8.onnx"));
            models.getTransducer().setJoiner(model.file(context, "joiner.int8.onnx"));
        } else {
            models.setModelType("whisper");
            models.getWhisper().setEncoder(model.file(context, "encoder.int8.onnx"));
            models.getWhisper().setDecoder(model.file(context, "decoder.int8.onnx"));
            models.getWhisper().setLanguage(model.language());
            models.getWhisper().setTask("transcribe");
        }
        recognizer = new OfflineRecognizer(null, config);
        loadedModel = model;
    }

    static String transcribe(Context context, float[] audio) throws IOException {
        warm(context);
        float peak = 0;
        for (float sample : audio) peak = Math.max(peak, Math.abs(sample));
        if (peak > 0 && peak < 0.2f) {
            float gain = Math.min(8, 0.5f / peak);
            for (int i = 0; i < audio.length; i++) audio[i] *= gain;
        }
        StringBuilder result = new StringBuilder();
        int offset = 0;
        int segment = SAMPLE_RATE * 20;
        while (offset < audio.length && !Thread.currentThread().isInterrupted()) {
            int end = Math.min(audio.length, offset + segment);
            if (end < audio.length) end = pauseNear(audio, end);
            OfflineStream stream = recognizer.createStream();
            try {
                stream.acceptWaveform(Arrays.copyOfRange(audio, offset, end), SAMPLE_RATE);
                recognizer.decode(stream);
                String text = recognizer.getResult(stream).getText().strip();
                if (!text.isEmpty()) {
                    if (result.length() > 0) result.append(' ');
                    result.append(text);
                }
            } finally {
                stream.release();
            }
            offset = end;
        }
        return result.toString();
    }

    static void unloadIfDifferent(SpeechModels.Model model) {
        if (!model.equals(loadedModel)) unload();
    }

    static void unload() {
        if (recognizer != null) {
            recognizer.release();
            recognizer = null;
            loadedModel = null;
        }
    }

    private static int pauseNear(float[] audio, int end) {
        int frame = SAMPLE_RATE / 20;
        int best = end;
        double lowest = Double.MAX_VALUE;
        for (int start = end - 2 * SAMPLE_RATE; start + frame <= end; start += frame) {
            double energy = 0;
            for (int i = start; i < start + frame; i++) energy += audio[i] * audio[i];
            if (energy < lowest) {
                lowest = energy;
                best = start + frame / 2;
            }
        }
        return best;
    }

    static final class Capture {
        private volatile boolean stopped;
        private volatile boolean cancelled;

        void stop(boolean discard) {
            if (discard) cancelled = true;
            stopped = true;
        }

        float[] read() throws IOException {
            if (stopped) return new float[0];
            int minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minimum < 0) throw new IOException("Microphone format unavailable");
            AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, 4096));
            try {
                if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Microphone unavailable");
                mic.startRecording();
                if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Microphone unavailable");
                float[] samples = new float[SAMPLE_RATE * MAX_SECONDS];
                short[] chunk = new short[512];
                int total = 0;
                boolean heardSound = false;
                while (!stopped && total < samples.length) {
                    int count = mic.read(chunk, 0, Math.min(chunk.length, samples.length - total), AudioRecord.READ_BLOCKING);
                    if (count <= 0) throw new IOException("Microphone stopped");
                    double energy = 0;
                    for (int i = 0; i < count; i++) {
                        float level = chunk[i] / 32768f;
                        samples[total++] = level;
                        energy += level * level;
                    }
                    if (energy / count > 0.0000005) heardSound = true;
                }
                return cancelled || !heardSound || total < SAMPLE_RATE / 4
                        ? new float[0] : Arrays.copyOf(samples, total);
            } finally {
                mic.release();
            }
        }
    }
}
