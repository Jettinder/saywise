package it.voce;

import android.content.Context;
import java.io.File;

/** Whisper (whisper.cpp) running locally on the phone — the same models Handy uses on the PC. */
final class Whisper {
    static { System.loadLibrary("vocewhisper"); }

    private static native long init(String path);
    private static native void free(long ctx);
    private static native String transcribe(long ctx, float[] pcm, int threads, int audioCtx, int beam, String prompt, String lang);

    /** Preferred order: fast turbo first, then the full large model used by Handy, then anything ggml in the folder. */
    private static final String[] PREFERRED = {
        "ggml-large-v3-turbo-q8_0.bin", "ggml-large-v3-turbo-q5_0.bin", "ggml-large-v3-turbo.bin",
        "ggml-large-v3-q5_0.bin", "whisper-medium-q4_1.bin", "ggml-small.bin"
    };

    static File modelDir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "models");
        d.mkdirs();
        return d;
    }

    static File pickModel(Context c) {
        File dir = modelDir(c);
        String chosen = c.getSharedPreferences("voce", Context.MODE_PRIVATE).getString("model", null);
        if (chosen != null) { File f = new File(dir, chosen); if (f.isFile()) return f; }
        for (String n : PREFERRED) { File f = new File(dir, n); if (f.isFile() && f.length() > 1_000_000) return f; }
        File[] any = dir.listFiles((d, n) -> n.endsWith(".bin"));
        return any != null && any.length > 0 ? any[0] : null;
    }

    // ── shared instance for the voice input method: loaded on demand, freed after 3 idle minutes ──
    private static final Object LOCK = new Object();
    private static Whisper shared;
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable RELEASE = () -> new Thread(() -> {
        synchronized (LOCK) { if (shared != null) { shared.close(); shared = null; } }
    }, "saywise-free").start();

    private static Whisper sharedInstance(Context c) {
        synchronized (LOCK) {
            if (shared == null) { File f = pickModel(c); if (f != null) shared = load(f); }
            return shared;
        }
    }

    /** Starts loading the model in the background so it is ready when recording stops. */
    static void warm(Context c) {
        Context app = c.getApplicationContext();
        MAIN.removeCallbacks(RELEASE);
        new Thread(() -> sharedInstance(app), "saywise-warm").start();
    }

    static String runShared(Context c, short[] pcm, int n) {
        MAIN.removeCallbacks(RELEASE);
        try {
            Whisper w = sharedInstance(c.getApplicationContext());
            return w == null ? "" : w.run(pcm, n);
        } finally {
            MAIN.postDelayed(RELEASE, 180_000);
        }
    }

    private long ctx;
    final String name;

    private Whisper(long ctx, String name) { this.ctx = ctx; this.name = name; }

    static Whisper load(File f) {
        long c = init(f.getAbsolutePath());
        return c == 0 ? null : new Whisper(c, f.getName());
    }

    /** 16 kHz mono PCM16 → text. Normalises quiet recordings so you don't have to shout. */
    synchronized String run(short[] pcm, int n) {
        if (ctx == 0 || n < 16000 / 4) return "";
        float[] f = new float[Math.max(n, 16000)]; // whisper wants ≥1 s; pad with silence
        // gain: bring the loud part of speech (99.5th percentile) to ~0.6 full scale, max 12×
        int[] hist = new int[4097];
        for (int i = 0; i < n; i++) hist[Math.min(4096, Math.abs(pcm[i]) >> 3)]++;
        int target = n / 200, acc = 0, p = 4096;
        for (; p > 0; p--) { acc += hist[p]; if (acc >= target) break; }
        float level = Math.max(1, p << 3) / 32768f;
        float gain = Math.max(1f, Math.min(12f, 0.6f / level));
        for (int i = 0; i < n; i++) {
            float v = pcm[i] / 32768f * gain;
            f[i] = v > 1f ? 1f : (v < -1f ? -1f : v);
        }
        // remove DC offset
        double mean = 0; for (int i = 0; i < n; i++) mean += f[i]; mean /= n;
        for (int i = 0; i < n; i++) f[i] -= (float) mean;

        int threads = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() - 2));
        // shorter clips don't need the full 30 s encoder window: big speed-up, same text
        float seconds = f.length / 16000f;
        int audioCtx = seconds < 20f ? Math.min(1500, (int) Math.ceil(seconds * 50) + 200) : 0;
        String prompt = "Ciao, ecco il testo dettato con la punteggiatura corretta.";
        String out = transcribe(ctx, f, threads, audioCtx, 1, prompt, "it");
        return clean(out);
    }

    private static String clean(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\[[^\\]]*\\]|\\([^)]*(musica|applausi|risate|music)[^)]*\\)", " ");
        s = s.replaceAll("\\s+", " ").trim();
        // classic whisper hallucinations on silence
        String low = s.toLowerCase();
        if (low.matches("(sottotitoli|grazie per la visione|amara\\.org|sottotitoli creati).*") && s.length() < 80) return "";
        return s;
    }

    synchronized void close() { if (ctx != 0) { free(ctx); ctx = 0; } }
}
