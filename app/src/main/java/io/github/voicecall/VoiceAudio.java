// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;

import com.github.luben.zstd.ZstdInputStream;
import com.sun.jna.NativeLibrary;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipInputStream;

final class VoiceAudio implements AutoCloseable {
    private static final int RATE = 16000;
    private static final int VOSK_SHORT_ANSWER = 1;
    static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    private final Context context;
    private final boolean russian;
    private final SystemSpeech speech;

    VoiceAudio(Context context, boolean russian) {
        this.context = context;
        this.russian = russian;
        speech = new SystemSpeech(context, russian);
    }

    void removeOldVoiceAssets() {
        for (String name : List.of("piper-denis-medium-v1", "piper-joe-medium-v1", "piper-phoneme-data-1.8.0", "kitten-pico-ru-v1", "kitten-pico-en-v1", "phoneme-data-ru-en-v1")) {
            var directory = new File(context.getNoBackupFilesDir(), name).toPath();
            if (!Files.isDirectory(directory)) continue;
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder())
                        .collect(java.util.stream.Collectors.toList())) {
                    Files.deleteIfExists(path);
                }
            } catch (IOException ignored) {
                android.util.Log.w("VoiceCall", "Could not remove obsolete voice assets");
            }
        }
    }

    Model openModel() throws IOException, InterruptedException {
        String name = russian ? "vosk-model-small-ru-0.22" : "vosk-model-small-en-us-0.15";
        // Vosk logs the grammar, including contact names, at INFO level.
        LibVosk.setLogLevel(LogLevel.WARNINGS);
        return new Model(new File(unpack(name), name).getAbsolutePath());
    }

    private File unpack(String name) throws IOException, InterruptedException {
        File destination = new File(context.getNoBackupFilesDir(), name);
        File marker = new File(destination, ".complete");
        if (marker.isFile()) return destination;

        Files.createDirectories(destination.toPath());
        String asset = "voice/" + name + ".zip.zst";
        try (var raw = context.getAssets().open(asset);
             var zip = new ZipInputStream(new ZstdInputStream(raw))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                checkCancelled();
                var path = destination.toPath().resolve(entry.getName()).normalize();
                if (!path.startsWith(destination.toPath())) throw new IOException("Invalid asset archive");
                if (entry.isDirectory()) {
                    Files.createDirectories(path);
                } else {
                    Files.createDirectories(path.getParent());
                    Files.copy(zip, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        Files.createFile(marker.toPath());
        return destination;
    }

    void speak(String text) throws Exception {
        speech.speak(text);
    }

    @Override public void close() {
        speech.close();
    }

    List<String> listen(Model model, List<String> grammar, String prompt) throws Exception {
        return listen(model, grammar, Set.of(), null, prompt);
    }

    List<String> contactPhrases(Model model, ContactDirectory directory) {
        var findWord = NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
        return directory.recognitionPhrases(word -> findWord.invokeInt(new Object[]{model, word}) > 0);
    }

    List<String> listenForName(Model model, List<String> phrases, String stopWord, String prompt) throws Exception {
        return listen(model, null, new LinkedHashSet<>(phrases), stopWord, prompt);
    }

    @SuppressLint("MissingPermission") // The activity checks all runtime permissions first.
    private List<String> listen(Model model, List<String> grammar, Set<String> contactPhrases,
                                String stopWord, String prompt) throws Exception {
        checkCancelled();
        AudioRecord recorder = openRecorder();
        int rate = recorder.getSampleRate();
        try (Recognizer recognizer = grammar == null ? new Recognizer(model, rate)
                     : new Recognizer(model, rate, new JSONArray(grammar).toString());
             Recognizer cancellation = stopWord == null ? null : new Recognizer(model, rate,
                     new JSONArray(List.of(stopWord, "[unk]")).toString());
             Recognizer guided = contactPhrases.isEmpty() ? null : new Recognizer(model, rate,
                     new JSONArray(contactPhrases).put(stopWord).put("[unk]").toString())) {
            if (grammar == null) recognizer.setMaxAlternatives(4);
            else recognizer.setEndpointerMode(VOSK_SHORT_ANSWER);
            if (cancellation != null) cancellation.setWords(true);
            if (guided != null) guided.setWords(true);
            speak(prompt);
            recorder.startRecording();
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Microphone unavailable");
            }
            short[] samples = new short[rate / 20];
            long deadline = SystemClock.elapsedRealtime() + 7000;
            while (SystemClock.elapsedRealtime() < deadline) {
                checkCancelled();
                int count = recorder.read(samples, 0, samples.length, AudioRecord.READ_BLOCKING);
                if (count <= 0) throw new IOException("Microphone read failed");
                if (cancellation != null && cancellation.acceptWaveForm(samples, count)
                        && recognizedStop(cancellation.getResult(), stopWord)) {
                    return List.of(stopWord);
                }
                // Use the free recognizer to determine the utterance boundary for both results.
                if (guided != null) guided.acceptWaveForm(samples, count);
                if (recognizer.acceptWaveForm(samples, count)) {
                    List<String> result = results(recognizer.getResult());
                    if (guided != null) {
                        addContactResult(result, guided.getResult(), contactPhrases, stopWord);
                    }
                    if (!result.isEmpty()) {
                        return cancellation != null
                                && recognizedStop(cancellation.getFinalResult(), stopWord)
                                ? List.of(stopWord) : result;
                    }
                }
            }
            if (cancellation != null && recognizedStop(cancellation.getFinalResult(), stopWord)) {
                return List.of(stopWord);
            }
            List<String> result = results(recognizer.getFinalResult());
            if (guided != null) {
                addContactResult(result, guided.getFinalResult(), contactPhrases, stopWord);
            }
            return result;
        } finally {
            recorder.release();
        }
    }

    private static void addContactResult(List<String> result, String json, Set<String> phrases,
                                         String stopWord) throws org.json.JSONException {
        if (recognizedStop(json, stopWord)) {
            result.add(0, stopWord);
            return;
        }
        String phrase = contactResult(json, phrases);
        if (!phrase.isEmpty() && !result.contains(phrase)) result.add(Math.min(1, result.size()), phrase);
    }

    static String contactResult(String json, Set<String> phrases) throws org.json.JSONException {
        JSONObject result = new JSONObject(json);
        String phrase = result.optString("text");
        JSONArray words = result.optJSONArray("result");
        if (!phrases.contains(phrase) || words == null || words.length() == 0) return "";
        for (int i = 0; i < words.length(); i++) {
            if (words.getJSONObject(i).optDouble("conf", 0) < 0.78) return "";
        }
        return phrase;
    }

    @SuppressLint("MissingPermission") // The activity checks microphone permission first.
    private AudioRecord openRecorder() throws IOException {
        for (int rate : new int[]{RATE, 48000, 44100}) {
            int minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) continue;
            AudioRecord recorder;
            try {
                recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minimum, rate / 4));
            } catch (IllegalArgumentException unsupported) {
                continue;
            }
            if (recorder.getState() == AudioRecord.STATE_INITIALIZED) return recorder;
            recorder.release();
        }
        throw new IOException("Microphone format unavailable");
    }

    private static boolean recognizedStop(String json, String stopWord) throws org.json.JSONException {
        JSONObject result = new JSONObject(json);
        JSONArray words = result.optJSONArray("result");
        String text = result.optString("text");
        if ((!stopWord.equals(text) && !("[unk] " + stopWord).equals(text))
                || words == null || words.length() == 0) {
            return false;
        }
        JSONObject last = words.getJSONObject(words.length() - 1);
        return stopWord.equals(last.optString("word")) && last.optDouble("conf", 0) >= 0.85;
    }

    private static List<String> results(String json) throws org.json.JSONException {
        JSONObject result = new JSONObject(json);
        JSONArray alternatives = result.optJSONArray("alternatives");
        List<String> phrases = new ArrayList<>();
        if (alternatives == null) {
            String text = result.optString("text").strip();
            if (!text.isEmpty()) phrases.add(text);
        } else {
            for (int i = 0; i < alternatives.length(); i++) {
                String text = alternatives.getJSONObject(i).optString("text").strip();
                if (!text.isEmpty()) phrases.add(text);
            }
        }
        return phrases;
    }

    private static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}



