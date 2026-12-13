package it.voce;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class Home extends Activity {
    private static final int PAPER = 0xFFF7F6F2;
    private static final int INK = 0xFF141414;
    private static final int SOFT = 0xFF6E6C66;
    private static final int LINE = 0xFFE3E1DA;
    private static final int GREEN = 0xFF2E9E6A;

    private LinearLayout rows;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView(); // the decor must exist before asking for the insets controller
        WindowInsetsController ic = getWindow().getInsetsController();
        if (ic != null) ic.setSystemBarsAppearance(
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(28), dp(72), dp(28), dp(40));
        scroll.addView(root);
        setContentView(scroll);

        TextView title = text("Saywise", 34, INK);
        title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        root.addView(title);
        TextView lead = text("Detta in qualsiasi app.\nTutto resta sul telefono.", 17, SOFT);
        lead.setPadding(0, dp(10), 0, dp(36));
        root.addView(lead);

        root.addView(line());
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        root.addView(rows);

        root.addView(label("Prova"));
        EditText test = new EditText(this);
        test.setHint("Tocca qui, poi il cerchio sopra la tastiera");
        test.setHintTextColor(0xFFA5A39C);
        test.setTextColor(INK);
        test.setTextSize(17);
        test.setMinLines(2);
        test.setGravity(Gravity.TOP | Gravity.START);
        test.setPadding(0, dp(8), 0, dp(12));
        GradientDrawable plain = new GradientDrawable();
        plain.setColor(PAPER);
        test.setBackground(plain);
        root.addView(test);
        root.addView(line());

        TextView how = text("Tocca il cerchio per iniziare e toccalo di nuovo per inserire il testo. Trascinalo per metterlo dove ti è comodo.", 15, SOFT);
        how.setPadding(0, dp(22), 0, 0);
        root.addView(how);
        TextView notes = text("La musica continua a suonare mentre detti. Durante una chiamata Android può tenere il microfono per sé: in quel caso te lo segnalo.", 15, SOFT);
        notes.setPadding(0, dp(12), 0, 0);
        root.addView(notes);

        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));
        TextView foot = text("Whisper in locale · nessun account · campi password esclusi", 12, 0xFFA5A39C);
        foot.setPadding(0, dp(40), 0, 0);
        root.addView(foot);
    }

    @Override public void onResume() { super.onResume(); update(); }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { super.onRequestPermissionsResult(code, p, r); update(); }

    private void update() {
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0;
        rows.removeAllViews();
        rows.addView(row("Microfono", mic, v -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1)));
        rows.addView(line());
        rows.addView(row("Accessibilità", serviceEnabled(), v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        rows.addView(line());
        android.content.SharedPreferences prefs = getSharedPreferences("voce", MODE_PRIVATE);
        boolean bubbleOn = prefs.getBoolean("bubble", true);
        View.OnClickListener flip = v -> { prefs.edit().putBoolean("bubble", !bubbleOn).apply(); update(); };
        View bubbleRow = row("Cerchio flottante", bubbleOn, flip);
        bubbleRow.setOnClickListener(flip);
        rows.addView(bubbleRow);
        rows.addView(line());
        boolean ime = false;
        for (android.view.inputmethod.InputMethodInfo i : getSystemService(android.view.inputmethod.InputMethodManager.class).getEnabledInputMethodList())
            if (getPackageName().equals(i.getPackageName()) && i.getServiceName().endsWith("VoiceIme")) ime = true;
        rows.addView(row("Tasto microfono della tastiera", ime, v -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
        rows.addView(line());
        java.io.File m = Whisper.pickModel(this);
        String mname = m == null ? "Modello Whisper" : "Whisper " + m.getName().replace("ggml-", "").replace(".bin", "");
        rows.addView(row(mname, m != null, v -> {}));
        rows.addView(line());
    }

    private boolean serviceEnabled() {
        AccessibilityManager am = getSystemService(AccessibilityManager.class);
        for (AccessibilityServiceInfo info : am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null
                && getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)) return true;
        }
        return false;
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 13, SOFT);
        t.setPadding(0, dp(28), 0, 0);
        return t;
    }

    private View line() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2)));
        return v;
    }

    private LinearLayout row(String name, boolean on, View.OnClickListener fix) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(18), 0, dp(18));
        r.addView(text(name, 17, INK), new LinearLayout.LayoutParams(0, -2, 1f));
        if (on) {
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(GREEN);
            dot.setBackground(g);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(7), dp(7));
            lp.rightMargin = dp(8);
            r.addView(dot, lp);
            r.addView(text("attivo", 15, SOFT));
        } else {
            TextView act = text("Attiva", 15, INK);
            act.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            act.setPaintFlags(act.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            r.addView(act);
            r.setOnClickListener(fix);
        }
        return r;
    }
}
