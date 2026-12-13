package it.voce;

import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;

/**
 * Voice input method: lets a keyboard's own microphone key hand dictation over to Saywise.
 * The keyboard switches to this IME, it records, transcribes with Whisper, commits the text
 * and switches back to the keyboard.
 */
public class VoiceIme extends InputMethodService {
    private static final int RATE = 16000;
    private static final int PAPER = 0xFFF7F6F2, SOFT = 0xFF6E6C66;

    private final Handler main = new Handler(Looper.getMainLooper());
    private BubbleView bubble;
    private TextView hint;
    private Rec rec;
    private long session;

    @Override public View onCreateInputView() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(PAPER);
        root.setPadding(0, Math.round(22 * d), 0, Math.round(18 * d));

        bubble = new BubbleView(this);
        bubble.setOnClickListener(v -> { if (rec != null) finish(); else begin(); });
        FrameLayout holder = new FrameLayout(this);
        holder.addView(bubble, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(holder, new LinearLayout.LayoutParams(-1, Math.round(84 * d)));

        hint = new TextView(this);
        hint.setTextColor(SOFT);
        hint.setTextSize(14);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Math.round(10 * d), 0, Math.round(14 * d));
        root.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        TextView back = new TextView(this);
        back.setText("Tastiera");
        back.setTextColor(0xFF141414);
        back.setTextSize(15);
        back.setPadding(Math.round(28 * d), Math.round(12 * d), Math.round(28 * d), Math.round(12 * d));
        back.setOnClickListener(v -> { cancel(); leave(); });
        root.addView(back, new LinearLayout.LayoutParams(-2, -2));
        return root;
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (!restarting && rec == null) begin();
    }

    @Override public void onFinishInputView(boolean finishing) { cancel(); super.onFinishInputView(finishing); }
    @Override public void onDestroy() { cancel(); super.onDestroy(); }

    private void say(String s) { if (hint != null) hint.setText(s); }
    private void leave() { if (!switchToPreviousInputMethod()) requestHideSelf(0); }

    private void begin() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            say("Abilita il microfono in Saywise"); return;
        }
        if (Whisper.pickModel(this) == null) { say("Manca il modello Whisper: vedi le istruzioni"); return; }
        Whisper.warm(this);
        rec = new Rec(++session);
        rec.start();
        if (bubble != null) { bubble.setState(BubbleView.RECORDING); bubble.performHapticFeedback(HapticFeedbackConstants.CONFIRM); }
        say("Parla, poi tocca il cerchio");
    }

    private void finish() {
        if (rec == null || rec.stop) return;
        rec.stop = true;
        if (bubble != null) { bubble.setState(BubbleView.BUSY); bubble.performHapticFeedback(HapticFeedbackConstants.CONFIRM); }
        say("Trascrivo…");
    }

    private void cancel() {
        ++session;
        if (rec != null) { rec.cancelled = true; rec = null; }
        if (bubble != null) bubble.setState(BubbleView.IDLE);
    }

    private void done(long id, String text, String error) {
        if (id != session) return;
        rec = null;
        if (bubble != null) bubble.setState(BubbleView.IDLE);
        if (error != null) { say(error); return; }
        if (text == null || text.isEmpty()) { say("Nessuna parola riconosciuta. Tocca il cerchio per riprovare"); return; }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            CharSequence b = ic.getTextBeforeCursor(1, 0);
            String before = b == null ? "" : b.toString();
            if (before.isEmpty() || ".!?\n".contains(before)) text = Character.toUpperCase(text.charAt(0)) + text.substring(1);
            if (!before.isEmpty() && !Character.isWhitespace(before.charAt(0))) text = " " + text;
            ic.commitText(text, 1);
        }
        say("");
        leave();
    }

    private final class Rec extends Thread {
        final long id;
        volatile boolean stop, cancelled;
        Rec(long id) { super("saywise-ime"); this.id = id; }

        @Override public void run() {
            AudioManager am = getSystemService(AudioManager.class);
            boolean playing = am.isMusicActive();
            int source = playing ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.VOICE_RECOGNITION;
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bytes = Math.max(min, RATE / 5 * 2);
            AudioRecord r = null; AcousticEchoCanceler aec = null; NoiseSuppressor ns = null;
            short[] all = new short[RATE * 20]; int n = 0; long silent = 0;
            String error = null;
            try {
                r = new AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes * 2);
                if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                    r.release();
                    r = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes * 2);
                }
                if (playing && AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(r.getAudioSessionId()); if (aec != null) aec.setEnabled(true); }
                if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(r.getAudioSessionId()); if (ns != null) ns.setEnabled(true); }
                r.startRecording();
                short[] buf = new short[bytes / 2];
                long started = SystemClock.elapsedRealtime();
                while (!stop && !cancelled) {
                    int k = r.read(buf, 0, buf.length);
                    if (k <= 0) { if (k < 0) break; continue; }
                    if (n + k > all.length) all = Arrays.copyOf(all, Math.max(all.length * 2, n + k));
                    System.arraycopy(buf, 0, all, n, k); n += k;
                    long sum = 0; int peak = 0;
                    for (int i = 0; i < k; i++) { sum += (long) buf[i] * buf[i]; int a = Math.abs(buf[i]); if (a > peak) peak = a; }
                    if (peak < 8) silent += k;
                    float lvl = (float) Math.min(1.0, Math.max(0.0, (20 * Math.log10(Math.sqrt(sum / (double) k) + 1) - 30) / 45));
                    main.post(() -> { if (id == session && bubble != null) bubble.setLevel(lvl); });
                    if (SystemClock.elapsedRealtime() - started > 3 * 60_000L) stop = true;
                }
            } catch (Throwable t) {
                error = "Avvio del microfono non riuscito";
            } finally {
                if (r != null) { try { r.stop(); } catch (Exception ignored) {} r.release(); }
                if (aec != null) aec.release();
                if (ns != null) ns.release();
            }
            if (cancelled) return;
            String text = null;
            if (error == null) {
                if (n > RATE / 2 && silent >= (long) n * 98 / 100) error = "Il microfono è occupato da un'altra app";
                else {
                    try { text = Whisper.runShared(VoiceIme.this, all, n); }
                    catch (Throwable t) { error = "Trascrizione non riuscita"; }
                }
            }
            String tx = text, er = error;
            main.post(() -> done(id, tx, er));
        }
    }
}
