// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.telecom.TelecomManager;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import org.vosk.Model;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class MainActivity extends Activity {
    private static final int REQUEST_PERMISSIONS = 1;
    private static final String[] REQUIRED = {Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE};
    private static final ExecutorService VOICE = Executors.newSingleThreadExecutor();

    private boolean russian;
    private boolean requested;
    private boolean permissionResultReceived;
    private boolean resumed;
    private boolean started;
    private Future<?> work;
    private AudioManager audioManager;
    private AudioFocusRequest focus;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new View(this));
        getWindow().setLayout(1, 1);
        getWindow().setWindowAnimations(0);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        } else {
            suppressTransition();
        }
        russian = "ru".equals(Resources.getSystem().getConfiguration().getLocales().get(0).getLanguage());
        if (state != null && state.getBoolean("started")) {
            finish();
            return;
        }
        requested = state != null && state.getBoolean("requested");
        permissionResultReceived = state != null && state.getBoolean("permissionResultReceived");
    }

    @Override
    public void finish() {
        super.finish();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) suppressTransition();
    }

    @SuppressWarnings("deprecation")
    private void suppressTransition() {
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        begin();
    }

    private void begin() {
        if (!resumed || started || isFinishing()) return;
        String[] missing = Arrays.stream(REQUIRED)
                .filter(permission -> checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
                .toArray(String[]::new);
        if (missing.length > 0 && !requested) {
            requested = true;
            requestPermissions(missing, REQUEST_PERMISSIONS);
            return;
        }
        if (missing.length > 0 && !permissionResultReceived) return;
        started = true;
        audioManager = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(VoiceAudio.ATTRIBUTES)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) finish();
                }).build();
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            showError();
            finish();
            return;
        }
        boolean allowed = missing.length == 0;
        work = VOICE.submit(() -> runSession(allowed));
    }

    private void runSession(boolean allowed) {
        VoiceAudio audio = new VoiceAudio(getApplicationContext(), russian);
        try {
            if (!allowed) {
                audio.speak(russian ? "Для голосового звонка нужны разрешения на микрофон, контакты и вызовы."
                        : "Voice Call needs microphone, contacts, and phone permissions.");
                runOnUiThread(this::finish);
                return;
            }
            Configuration language = new Configuration(getResources().getConfiguration());
            language.setLocale(russian ? Locale.forLanguageTag("ru") : Locale.ENGLISH);
            String destination;
            try (Model model = audio.openModel()) {
                destination = new VoiceDialog(audio, russian).run(model,
                        () -> ContactDirectory.read(getContentResolver(),
                                createConfigurationContext(language).getResources()));
            }
            runOnUiThread(() -> complete(destination));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (SystemSpeech.Unavailable unavailable) {
            finishWithSpeechError(unavailable);
        } catch (Exception | LinkageError failed) {
            Log.w("VoiceCall", "Voice session failed: " + failed.getClass().getSimpleName());
            try {
                audio.speak(russian ? "Не удалось запустить голосовой вызов."
                        : "Voice Call couldn't complete the session.");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (SystemSpeech.Unavailable unavailable) {
                finishWithSpeechError(unavailable);
                return;
            } catch (Exception | LinkageError speechFailed) {
                runOnUiThread(this::showError);
            }
            runOnUiThread(this::finish);
        } finally {
            audio.close();
            audio.removeOldVoiceAssets();
        }
    }

    private void complete(String destination) {
        if (!resumed || isFinishing() || isDestroyed()) return;
        if (destination == null) {
            finish();
            return;
        }
        try {
            TelecomManager telecom = getSystemService(TelecomManager.class);
            if (telecom == null) throw new IllegalStateException("Telecom unavailable");
            if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("Call permission unavailable");
            }
            abandonFocus();
            telecom.placeCall(Uri.fromParts("tel", destination, null), null);
            finish();
        } catch (RuntimeException failed) {
            Log.w("VoiceCall", "Telecom rejected call: " + failed.getClass().getSimpleName());
            // Acquire playback focus again for the spoken failure message.
            if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                showError();
                finish();
                return;
            }
            work = VOICE.submit(() -> {
                try (VoiceAudio audio = new VoiceAudio(getApplicationContext(), russian)) {
                    audio.speak(russian ? "Не удалось начать вызов." : "Couldn't start the call.");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (SystemSpeech.Unavailable unavailable) {
                    finishWithSpeechError(unavailable);
                    return;
                } catch (Exception | LinkageError failedPlayback) {
                    runOnUiThread(this::showError);
                }
                runOnUiThread(this::finish);
            });
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == REQUEST_PERMISSIONS) {
            permissionResultReceived = true;
            begin();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("started", started);
        state.putBoolean("requested", requested);
        state.putBoolean("permissionResultReceived", permissionResultReceived);
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (started) {
            if (work != null) work.cancel(true);
            abandonFocus();
            finish();
        }
        super.onPause();
    }

    private void abandonFocus() {
        if (focus != null) audioManager.abandonAudioFocusRequest(focus);
    }

    private void showError() {
        if (!isFinishing() && !isDestroyed()) {
            Toast.makeText(this, russian ? "Голосовой вызов недоступен."
                    : "Voice Call is unavailable.", Toast.LENGTH_SHORT).show();
        }
    }

    private void finishWithSpeechError(SystemSpeech.Unavailable failure) {
        Log.w("VoiceCall", failure.getMessage());
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            String message = switch (failure.problem) {
                case ENGINE -> russian ? "Синтезатор речи не ответил." : "The speech engine did not respond.";
                case NO_OFFLINE_VOICE -> russian ? "Русский офлайн-голос недоступен."
                        : "No offline English voice is available.";
                case VOICE_DATA -> russian ? "Данные офлайн-голоса не загружены."
                        : "Offline voice data is missing.";
                case PLAYBACK -> russian ? "Не удалось воспроизвести речь." : "Speech playback failed.";
            };
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        });
    }
}
