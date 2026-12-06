// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import java.util.Comparator;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

final class SystemSpeech implements AutoCloseable {
    enum Problem { ENGINE, NO_OFFLINE_VOICE, VOICE_DATA, PLAYBACK }

    static final class Unavailable extends Exception {
        final Problem problem;

        private Unavailable(Problem problem, String details) {
            super(details);
            this.problem = problem;
        }
    }

    private record Playback(int status, boolean started) {}

    private final Context context;
    private final Locale locale;
    private final String iso3Language;
    private TextToSpeech engine;
    private Voice activeVoice;
    private Iterator<Voice> alternatives;
    private Bundle legacyParameters;
    private boolean legacyAttempted;
    private boolean ready;

    SystemSpeech(Context context, boolean russian) {
        this.context = context;
        this.locale = russian ? Locale.forLanguageTag("ru-RU") : Locale.US;
        iso3Language = locale.getISO3Language();
    }

    private void prepare() throws Exception {
        if (ready) return;
        if (engine != null) throw new Unavailable(Problem.ENGINE, "TTS initialization already failed");
        CompletableFuture<Integer> initialized = new CompletableFuture<>();
        engine = new TextToSpeech(context, initialized::complete);
        try {
            if (initialized.get(8, TimeUnit.SECONDS) != TextToSpeech.SUCCESS) {
                throw new Unavailable(Problem.ENGINE, "TTS engine rejected initialization");
            }
        } catch (TimeoutException timedOut) {
            throw new Unavailable(Problem.ENGINE, "TTS engine did not initialize in time");
        }
        Voice voice = engine.getVoice();
        if (isLocalVoice(voice)) activeVoice = voice;
        if (engine.setAudioAttributes(VoiceAudio.ATTRIBUTES) != TextToSpeech.SUCCESS) {
            throw new Unavailable(Problem.PLAYBACK, "TTS rejected audio attributes");
        }
        ready = true;
    }

    private boolean isLocalVoice(Voice voice) {
        if (voice == null || voice.getLocale() == null || voice.isNetworkConnectionRequired()) return false;
        String language = voice.getLocale().getLanguage();
        return (locale.getLanguage().equals(language) || iso3Language.equals(language))
                && (voice.getFeatures() == null
                    || !voice.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
    }

    private boolean selectAlternative() throws InterruptedException {
        if (alternatives == null) {
            Set<Voice> voices = engine.getVoices();
            String currentVoiceName = activeVoice == null ? null : activeVoice.getName();
            alternatives = (voices == null ? Set.<Voice>of() : voices).stream()
                    .filter(this::isLocalVoice)
                    .filter(voice -> !voice.getName().equals(currentVoiceName))
                    .sorted(Comparator.<Voice, Boolean>comparing(voice -> !locale.equals(voice.getLocale()))
                            .thenComparing(Comparator.comparingInt(Voice::getQuality).reversed())
                            .thenComparingInt(Voice::getLatency)
                            .thenComparing(Voice::getName))
                    .iterator();
        }
        while (alternatives.hasNext()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Voice voice = alternatives.next();
            int status = engine.setVoice(voice);
            if (status == TextToSpeech.SUCCESS) {
                activeVoice = voice;
                return true;
            }
            Log.w("VoiceCall", "TTS rejected a local voice: " + status);
        }
        if (legacyAttempted) return false;
        legacyAttempted = true;
        return selectLegacyVoice(locale) || selectLegacyVoice(Locale.forLanguageTag(locale.getLanguage()));
    }

    @SuppressWarnings("deprecation") // Some Android engines advertise offline synthesis per locale.
    private boolean selectLegacyVoice(Locale language) {
        Set<String> features = engine.getFeatures(language);
        if (features == null || !features.contains(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS)
                || features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                || engine.setLanguage(language) < TextToSpeech.LANG_AVAILABLE) return false;
        Voice voice = engine.getVoice();
        if (voice != null && !isLocalVoice(voice)) return false;

        legacyParameters = new Bundle();
        legacyParameters.putString(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, "true");
        activeVoice = voice;
        return true;
    }

    void speak(String text) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        prepare();
        if (activeVoice == null && legacyParameters == null && !selectAlternative()) {
            throw new Unavailable(Problem.NO_OFFLINE_VOICE, "TTS has no usable offline voice for " + locale);
        }
        while (true) {
            Playback result = play(text);
            int status = result.status();
            if (status == TextToSpeech.SUCCESS) return;
            if (!result.started() && canTryAnotherVoice(status) && selectAlternative()) continue;
            Problem problem = status == TextToSpeech.ERROR_NOT_INSTALLED_YET ? Problem.VOICE_DATA : Problem.PLAYBACK;
            throw new Unavailable(problem, "TTS playback failed: " + status);
        }
    }

    private static boolean canTryAnotherVoice(int status) {
        return status == TextToSpeech.ERROR_NOT_INSTALLED_YET || status == TextToSpeech.ERROR_SYNTHESIS
                || status == TextToSpeech.ERROR_NETWORK || status == TextToSpeech.ERROR_NETWORK_TIMEOUT;
    }

    private Playback play(String text) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String id = UUID.randomUUID().toString();
        AtomicBoolean started = new AtomicBoolean();
        CompletableFuture<Playback> spoken = new CompletableFuture<>();
        var listener = new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {
                if (id.equals(utteranceId)) started.set(true);
            }
            @Override public void onDone(String utteranceId) { complete(utteranceId, TextToSpeech.SUCCESS); }
            @Override public void onError(String utteranceId) { complete(utteranceId, TextToSpeech.ERROR); }
            @Override public void onError(String utteranceId, int errorCode) { complete(utteranceId, errorCode); }
            @Override public void onStop(String utteranceId, boolean interrupted) { complete(utteranceId, TextToSpeech.ERROR); }

            private void complete(String utteranceId, int status) {
                if (id.equals(utteranceId)) spoken.complete(new Playback(status, started.get()));
            }
        };
        if (engine.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) {
            throw new Unavailable(Problem.ENGINE, "TTS rejected the playback listener");
        }
        int status = engine.speak(text, TextToSpeech.QUEUE_FLUSH, legacyParameters, id);
        if (status != TextToSpeech.SUCCESS) return new Playback(status, started.get());
        try {
            return spoken.get(90, TimeUnit.SECONDS);
        } catch (TimeoutException timedOut) {
            engine.stop();
            throw new Unavailable(Problem.PLAYBACK, "TTS playback did not finish in time");
        }
    }

    @Override public void close() {
        if (engine != null) {
            engine.stop();
            engine.shutdown();
        }
    }
}
