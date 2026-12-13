package it.voce;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import android.widget.Toast;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.StorageService;

/**
 * Saywise — dictation bubble above the keyboard.
 *
 * Audio is captured with AudioRecord directly (no audio focus is requested), so music keeps playing.
 * When something is playing, the VOICE_COMMUNICATION source is used with the platform echo canceller,
 * which subtracts the phone's own playback from the microphone signal.
 */
public class Dictation extends AccessibilityService {
    private static final int RATE = 16000;
    private static final long MAX_SESSION_MS = 3 * 60_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Model model;
    private Capture capture;
    private BubbleView bubble;
    private float downRawX, downRawY;
    private int downX, downY;
    private boolean dragging;
    /** Position chosen by dragging: x from the right edge, y relative to the keyboard top. */
    private int savedX = Integer.MIN_VALUE, savedDy = Integer.MIN_VALUE;
    private boolean editing, loading, destroyed, stopping, startedOnDown;
    private long session;
    private final StringBuilder words = new StringBuilder();
    private String partial = "";

    // Google on-device recognizer (better Italian + punctuation). Vosk keeps running as a silent fallback.
    private SpeechRecognizer google;
    private final StringBuilder googleText = new StringBuilder();
    private boolean googleDone, googleFailed, finalized, googleDownloadAsked;
    private String voskText;
    private boolean voskSilent;
    private String voskFailure;
    private WindowManager.LayoutParams placement;
    // Whisper (same models as Handy on the PC), loaded once and kept in memory
    private volatile Whisper whisper;
    private volatile boolean whisperLoading;
    private String whisperText;
    /** The model (~1 GB) is loaded when dictation starts and released after a few idle minutes. */
    private final Runnable unloadWhisper = () -> {
        if (capture != null || whisperLoading) return;
        Whisper w = whisper;
        if (w != null) { whisper = null; new Thread(w::close, "voce-whisper-free").start(); }
    };
    private void scheduleUnload() { main.removeCallbacks(unloadWhisper); main.postDelayed(unloadWhisper, 180_000); }
    private int lastKeyboardTop;

    // ───────────────────────── input tracking ─────────────────────────

    @Override public InputMethod onCreateInputMethod() {
        return new InputMethod(this) {
            @Override public void onStartInput(EditorInfo info, boolean restarting) {
                super.onStartInput(info, restarting);
                int type = info.inputType & 0xfff;
                editing = (type & 15) == 1 && type != 129 && type != 145 && type != 225;
                if (!restarting) reset();
                refresh();
            }
            @Override public void onFinishInput() {
                editing = false; reset(); refresh(); super.onFinishInput();
            }
        };
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { refresh(); }
    @Override public void onInterrupt() { reset(); refresh(); }
    @Override protected void onServiceConnected() { load(); refresh(); }

    private void loadWhisper() {
        if (whisper != null || whisperLoading) return;
        java.io.File f = Whisper.pickModel(this);
        if (f == null) return;
        whisperLoading = true;
        new Thread(() -> {
            Whisper w = null;
            try { w = Whisper.load(f); } catch (Throwable t) { android.util.Log.e("Voce", "whisper", t); }
            Whisper loaded = w;
            main.post(() -> {
                whisperLoading = false;
                if (destroyed) { if (loaded != null) loaded.close(); return; }
                whisper = loaded;
                if (loaded == null) message("Modello Whisper non caricato: uso il riconoscimento di riserva");
                refresh();
            });
        }, "voce-whisper-load").start();
    }

    // ───────────────────────── model ─────────────────────────

    private void load() {
        if (loading || model != null) return;
        loading = true;
        StorageService.unpack(this, "vosk-model-small-it-0.22", "italiano", m -> {
            loading = false;
            if (destroyed) { m.close(); return; }
            model = m; refresh();
        }, e -> { loading = false; if (!destroyed) { message("Impossibile caricare il modello italiano"); refresh(); } });
    }

    // ───────────────────────── bubble ─────────────────────────

    private void createBubble() {
        android.content.SharedPreferences prefs = getSharedPreferences("bolla", MODE_PRIVATE);
        savedX = prefs.getInt("x", Integer.MIN_VALUE);
        savedDy = prefs.getInt("dy", Integer.MIN_VALUE);

        bubble = new BubbleView(this);

        int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        bubble.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX(); downRawY = e.getRawY();
                    downX = placement.x; downY = placement.y;
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > slop * 1.5) dragging = true;
                    if (dragging) {
                        int screenW = getResources().getDisplayMetrics().widthPixels;
                        placement.x = Math.max(0, Math.min(screenW - bubble.getWidth(), downX - Math.round(dx)));
                        placement.y = Math.max(0, downY + Math.round(dy));
                        getSystemService(WindowManager.class).updateViewLayout(bubble, placement);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (dragging) {
                        savedX = placement.x;
                        savedDy = placement.y - lastKeyboardTop;
                        getSharedPreferences("bolla", MODE_PRIVATE).edit().putInt("x", savedX).putInt("dy", savedDy).apply();
                        dragging = false;
                    } else if (capture == null) {
                        start();
                    } else {
                        finish();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false; return true;
                default:
                    return true;
            }
        });
    }

    private void refresh() {
        if (destroyed) return;
        WindowManager manager = getSystemService(WindowManager.class);
        Rect keyboard = new Rect();
        if (editing) {
            for (AccessibilityWindowInfo window : getWindows()) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    window.getBoundsInScreen(keyboard);
                    break;
                }
            }
        }
        if (keyboard.isEmpty() || !getSharedPreferences("voce", MODE_PRIVATE).getBoolean("bubble", true)) {
            if (bubble != null) { manager.removeView(bubble); bubble = null; reset(); }
            return;
        }
        lastKeyboardTop = keyboard.top;
        int y = Math.max(0, keyboard.top + (savedDy != Integer.MIN_VALUE ? savedDy : -dp(66)));
        if (bubble == null) {
            createBubble();
            y = Math.max(0, keyboard.top + (savedDy != Integer.MIN_VALUE ? savedDy : -dp(66)));
            placement = new WindowManager.LayoutParams(-2, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
            placement.gravity = Gravity.TOP | Gravity.END;
            placement.setFitInsetsTypes(0);
            placement.x = savedX != Integer.MIN_VALUE ? savedX : dp(12);
            placement.y = y;
            manager.addView(bubble, placement);
        } else if (placement.y != y && !dragging) {
            placement.y = y; manager.updateViewLayout(bubble, placement);
        }

        boolean recording = capture != null && !stopping;
        bubble.setState(recording ? BubbleView.RECORDING : (loading || stopping) ? BubbleView.BUSY : BubbleView.IDLE);
    }

    private String lastWords() {
        String s = words.toString().trim();
        return s.length() > 40 ? s.substring(s.length() - 40) : s;
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private void message(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    private void haptic() { if (bubble != null) bubble.performHapticFeedback(HapticFeedbackConstants.CONFIRM); }

    // ───────────────────────── recording ─────────────────────────

    private void start() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            message("Abilita il microfono in Saywise"); return;
        }
        if (model == null) { load(); refresh(); return; }
        loadWhisper();
        reset();
        long id = ++session;
        capture = new Capture(id, model);
        capture.googleOut = startGoogle(id);
        capture.start();
        main.removeCallbacks(unloadWhisper);
        haptic();
        refresh();
    }

    private void finish() {
        if (capture != null && !stopping) {
            stopping = true;
            capture.stopRequested = true;
            haptic();
            refresh();
        }
    }

    private void reset() {
        ++session;
        if (capture != null) { capture.cancelled = true; capture = null; }
        stopGoogle();
        stopping = false; partial = ""; words.setLength(0);
        scheduleUnload();
    }

    private void onResult(long id, String json) {
        if (id != session) return;
        String part = textOf(json, "text");
        if (!part.isEmpty()) words.append(part).append(' ');
        partial = "";
        refresh();
    }

    private void onPartial(long id, String json) {
        if (id != session) return;
        String p = textOf(json, "partial");
        String shown = (lastWords() + " " + p).trim();
        partial = shown;
    }

    private void onFinal(long id, String json, boolean silent, String failure, String wText) {
        if (id != session) return;
        whisperText = wText;
        String part = textOf(json, "text");
        if (!part.isEmpty()) words.append(part).append(' ');
        voskText = words.toString().trim();
        voskSilent = silent;
        voskFailure = failure;
        if (google == null || googleDone) finalizeSession(id);
        else main.postDelayed(() -> finalizeSession(id), 2500); // give Google time to deliver the last segment
    }

    private void finalizeSession(long id) {
        if (id != session || finalized || voskText == null) return;
        finalized = true;
        String g = googleText.toString().trim();
        String text = (whisperText != null && !whisperText.isEmpty()) ? whisperText
            : (!googleFailed && !g.isEmpty()) ? g : voskText;
        if (voskFailure != null) message(voskFailure);
        else if (voskSilent) message("Il microfono è occupato (ad esempio da una chiamata): Android non lo condivide");
        else if (!text.isEmpty() && editing) insert(text);
        else if (editing) message("Nessuna parola riconosciuta");
        stopGoogle();
        capture = null;
        scheduleUnload();
        stopping = false; partial = ""; words.setLength(0);
        refresh();
    }

    // ───────────────────────── Google on-device engine ─────────────────────────

    /** Starts the on-device recognizer fed with our own audio; returns the pipe to write PCM into, or null. */
    private OutputStream startGoogle(long id) {
        googleText.setLength(0);
        googleDone = false; googleFailed = false; finalized = false;
        voskText = null; voskSilent = false; voskFailure = null; whisperText = null;
        if (whisper != null || whisperLoading) return null;
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return null;
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT");
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            intent.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);
            intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE);
            google = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
            google.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] bytes) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle b) {}
                @Override public void onEvent(int t, Bundle b) {}
                @Override public void onSegmentResults(Bundle b) { if (id == session) appendGoogle(b); }
                @Override public void onEndOfSegmentedSession() { if (id == session) { googleDone = true; finalizeSession(id); } }
                @Override public void onResults(Bundle b) { if (id == session) { appendGoogle(b); googleDone = true; finalizeSession(id); } }
                @Override public void onError(int error) {
                    if (id != session) return;
                    if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) {
                        requestItalianModel(intent);
                    }
                    boolean benign = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
                    if (!benign && googleText.length() == 0) googleFailed = true;
                    googleDone = true;
                    finalizeSession(id);
                }
            });
            google.startListening(intent);
            pipe[0].close(); // the recognizer holds its own copy
            return new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
        } catch (Throwable t) {
            stopGoogle();
            googleFailed = true;
            return null;
        }
    }

    private void appendGoogle(Bundle b) {
        ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) {
            googleText.append(r.get(0).trim()).append(' ');
        }
    }

    private void requestItalianModel(Intent intent) {
        if (googleDownloadAsked || google == null) return;
        googleDownloadAsked = true;
        try {
            google.triggerModelDownload(intent);
            message("Scarico il modello italiano di Google: dalla prossima dettatura la qualità sarà migliore");
        } catch (Throwable ignored) {}
    }

    private void stopGoogle() {
        if (google != null) {
            try { google.cancel(); } catch (Throwable ignored) {}
            try { google.destroy(); } catch (Throwable ignored) {}
            google = null;
        }
    }

    private static String textOf(String json, String key) {
        try { return new JSONObject(json).optString(key).trim(); } catch (Exception e) { return ""; }
    }

    private void insert(String text) {
        InputMethod im = getInputMethod();
        if (im == null) return;
        InputMethod.AccessibilityInputConnection editor = im.getCurrentInputConnection();
        if (editor == null) return;
        SurroundingText around = editor.getSurroundingText(1, 1, 0);
        String before = around == null ? "" : around.getText().subSequence(0, Math.max(0, around.getSelectionStart())).toString();
        if (before.isEmpty() || ".!?\n".contains(before)) text = Character.toUpperCase(text.charAt(0)) + text.substring(1);
        if (!before.isEmpty() && !Character.isWhitespace(before.charAt(0))) text = " " + text;
        editor.commitText(text, 1, null);
    }

    /** Background capture: owns its AudioRecord and Recognizer, never touches the UI directly. */
    private final class Capture extends Thread {
        final long id;
        final Model model;
        volatile boolean stopRequested, cancelled;
        volatile OutputStream googleOut;
        short[] all = new short[RATE * 20];
        int allN;

        Capture(long id, Model model) { super("voce-capture"); this.id = id; this.model = model; }

        @Override public void run() {
            AudioManager am = getSystemService(AudioManager.class);
            int mode = am.getMode();
            boolean inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
            boolean playing = am.isMusicActive();
            // music playing → communication source + echo cancellation; otherwise plain voice recognition
            int source = (playing && !inCall) ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.VOICE_RECOGNITION;

            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bytes = Math.max(min, RATE / 5 * 2); // ~200 ms
            AudioRecord rec = null;
            AcousticEchoCanceler aec = null;
            NoiseSuppressor ns = null;
            AutomaticGainControl agc = null;
            Recognizer recognizer = null;
            String finalJson = "{}";
            String failure = null;
            long total = 0, silentSamples = 0;
            try {
                recognizer = new Recognizer(model, RATE);
                rec = new AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes * 2);
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                    rec.release();
                    rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes * 2);
                }
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("init");
                int sessionId = rec.getAudioSessionId();
                if (AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(sessionId); if (aec != null) aec.setEnabled(true); }
                if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(sessionId); if (ns != null) ns.setEnabled(true); }
                if (playing && AutomaticGainControl.isAvailable()) { agc = AutomaticGainControl.create(sessionId); if (agc != null) agc.setEnabled(true); }
                rec.startRecording();
                if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("start");

                short[] buf = new short[bytes / 2];
                byte[] pcm = null;
                long started = SystemClock.elapsedRealtime();
                long lastPartial = 0;
                while (!stopRequested && !cancelled) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n <= 0) { if (n < 0) break; continue; }
                    total += n;
                    if (allN + n > all.length) all = java.util.Arrays.copyOf(all, Math.max(all.length * 2, allN + n));
                    System.arraycopy(buf, 0, all, allN, n);
                    allN += n;
                    int peak = 0;
                    for (int i = 0; i < n; i++) { int a = Math.abs(buf[i]); if (a > peak) peak = a; }
                    if (peak < 8) silentSamples += n;
                    long sum = 0;
                    for (int i = 0; i < n; i++) sum += (long) buf[i] * buf[i];
                    double rms = Math.sqrt(sum / (double) n);
                    float lvl = (float) Math.min(1.0, Math.max(0.0, (20 * Math.log10(rms + 1) - 30) / 45));
                    main.post(() -> { if (id == session && bubble != null) bubble.setLevel(lvl); });
                    OutputStream g = googleOut;
                    if (g != null) {
                        if (pcm == null || pcm.length < n * 2) pcm = new byte[n * 2];
                        for (int i = 0; i < n; i++) { pcm[2 * i] = (byte) buf[i]; pcm[2 * i + 1] = (byte) (buf[i] >> 8); }
                        try { g.write(pcm, 0, n * 2); } catch (IOException e) { googleOut = null; }
                    }
                    if (recognizer.acceptWaveForm(buf, n)) {
                        String r = recognizer.getResult();
                        main.post(() -> onResult(id, r));
                    } else {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastPartial > 150) {
                            lastPartial = now;
                            String p = recognizer.getPartialResult();
                            main.post(() -> onPartial(id, p));
                        }
                    }
                    if (SystemClock.elapsedRealtime() - started > MAX_SESSION_MS) stopRequested = true;
                }
                if (!cancelled) finalJson = recognizer.getFinalResult();
            } catch (SecurityException e) {
                failure = "Abilita il microfono in Saywise";
            } catch (Exception e) {
                failure = "Avvio del microfono non riuscito";
            } finally {
                OutputStream g = googleOut;
                googleOut = null;
                if (g != null) { try { g.close(); } catch (IOException ignored) {} } // end of audio → Google finalizes
                if (rec != null) { try { rec.stop(); } catch (Exception ignored) {} rec.release(); }
                if (aec != null) aec.release();
                if (ns != null) ns.release();
                if (agc != null) agc.release();
                if (recognizer != null) recognizer.close();
            }
            if (cancelled) return;
            // a call (or another app with priority) gets the mic: Android delivers pure silence
            boolean silent = failure == null && total > RATE / 2 && silentSamples >= total * 98 / 100;
            String wt = null;
            Whisper w = whisper;
            long waitUntil = SystemClock.elapsedRealtime() + 20_000;
            while (w == null && whisperLoading && !cancelled && SystemClock.elapsedRealtime() < waitUntil) {
                try { Thread.sleep(40); } catch (InterruptedException e) { break; }
                w = whisper;
            }
            if (w != null && failure == null && !silent) {
                try { wt = w.run(all, allN); } catch (Throwable t) { android.util.Log.e("Voce", "whisper run", t); }
            }
            if (cancelled) return;
            String f = finalJson, err = failure, wtext = wt;
            main.post(() -> onFinal(id, f, silent, err, wtext));
        }
    }

    @Override public void onDestroy() {
        editing = false; reset(); refresh(); destroyed = true;
        if (model != null) model.close();
        if (whisper != null) { Whisper w = whisper; whisper = null; new Thread(w::close).start(); }
        super.onDestroy();
    }
}
