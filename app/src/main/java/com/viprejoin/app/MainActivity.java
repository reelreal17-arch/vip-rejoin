package com.viprejoin.app;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int YELLOW = 0xFFF2B632, RED = 0xFFD9534F, GRAY = 0xFF2A2F38, TEXT = 0xFFECEEF2, SOFT = 0xFFA6ADBA;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<String> packages = new ArrayList<>();
    private SharedPreferences prefs;
    private EditText link;
    private Spinner apps;
    private CheckBox root;
    private Button start, overlay, usage, install;
    private TextView status, log;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences(RejoinService.PREFS, MODE_PRIVATE);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(24), dp(20), dp(24));

        page.addView(text("VIP Rejoin", 26, TEXT, true));
        status = text("", 16, YELLOW, false);
        add(page, status, 4);

        add(page, text("VIP server link", 14, SOFT, false), 20);
        link = new EditText(this);
        link.setTextColor(TEXT);
        link.setHintTextColor(SOFT);
        link.setHint("https://www.roblox.com/share?code=...");
        link.setTextSize(15);
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        link.setText(prefs.getString(RejoinService.LINK, ""));
        add(page, link, 0);

        start = button("Start", YELLOW, 0xFF14171C);
        start.setOnClickListener(v -> { if (RejoinService.active) stop(); else start(); });
        add(page, start, 12);

        overlay = button("Allow \"Display over other apps\"", RED, TEXT);
        overlay.setOnClickListener(v -> askOverlay());
        add(page, overlay, 8);

        usage = button("Allow \"Usage access\" (sees when Roblox closes)", RED, TEXT);
        usage.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                toast("Pick VIP Rejoin and turn it on");
            } catch (RuntimeException e) {
                toast("This phone doesn't have that setting");
            }
        });
        add(page, usage, 8);

        install = button("Put script in auto execute", GRAY, TEXT);
        install.setOnClickListener(v -> installScript());
        add(page, install, 8);

        add(page, text("Roblox app", 14, SOFT, false), 20);
        apps = new Spinner(this);
        add(page, apps, 0);
        fillApps();

        root = new CheckBox(this);
        root.setText("My phone is rooted (closes Roblox more reliably)");
        root.setTextColor(TEXT);
        root.setChecked(prefs.getBoolean(RejoinService.ROOT, false));
        add(page, root, 8);

        add(page, text("What happened", 14, SOFT, false), 20);
        log = text("", 13, TEXT, false);
        log.setTypeface(Typeface.MONOSPACE);
        add(page, log, 4);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
    }

    /** Lists every installed app that opens Roblox links, so clones and Delta show up too. */
    private void fillApps() {
        PackageManager pm = getPackageManager();
        List<String> names = new ArrayList<>();
        for (ResolveInfo info : pm.queryIntentActivities(new Intent(Intent.ACTION_VIEW, Uri.parse("roblox://placeId=1")), 0)) {
            String name = info.activityInfo.packageName;
            if (packages.contains(name)) continue;
            packages.add(name);
            names.add(info.activityInfo.applicationInfo.loadLabel(pm) + " (" + name + ")");
        }
        if (packages.isEmpty()) {
            packages.add("com.roblox.client");
            names.add("Roblox not found, using com.roblox.client");
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        apps.setAdapter(adapter);
        apps.setSelection(Math.max(0, packages.indexOf(prefs.getString(RejoinService.APP, "com.roblox.client"))));
    }

    private void start() {
        String url = link.getText().toString().trim();
        if (VipLink.toDeepLink(url) == null) {
            toast("That doesn't look like a VIP server link");
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Turn this on first so it can reopen Roblox");
            askOverlay();
            return;
        }
        if (canSaveFiles()) installScript(); // keeps the script in Delta up to date
        prefs.edit().putString(RejoinService.LINK, url)
                .putString(RejoinService.APP, pickedApp())
                .putBoolean(RejoinService.ROOT, root.isChecked()).commit();
        startForegroundService(new Intent(this, RejoinService.class));
    }

    private void stop() {
        startService(new Intent(this, RejoinService.class).setAction(RejoinService.ACTION_STOP));
    }

    private void askOverlay() {
        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
    }

    private boolean canSaveFiles() {
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Asks for storage access if needed, then saves the script in Delta's auto execute folder. */
    private void installScript() {
        if (!canSaveFiles()) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
            return;
        }
        try {
            String script = readScript();
            List<File> saved = ScriptInstaller.install(Environment.getExternalStorageDirectory(), pickedApp(), script);
            if (saved.isEmpty()) {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Delta script", script));
                RejoinService.log("Couldn't find Delta's folder. Open Delta once, then try again. The script was copied instead.");
                toast("Couldn't find Delta's folder, so I copied the script instead");
                return;
            }
            for (File folder : saved) RejoinService.log("Script saved in " + folder.getPath());
            install.setText("Script is in auto execute \u2713");
            toast("Saved. Make sure Auto Execute is on in Delta's settings.");
        } catch (IOException e) {
            RejoinService.log("Couldn't save the script: " + e.getMessage());
            toast("Couldn't save the script");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (canSaveFiles()) installScript();
        else toast("It needs storage access to put the script in Delta's folder");
    }

    private String readScript() throws IOException {
        try (InputStream in = getAssets().open("rejoin_signal.lua")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }

    private String pickedApp() {
        int picked = apps.getSelectedItemPosition();
        return packages.get(picked == AdapterView.INVALID_POSITION ? 0 : picked);
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            boolean on = RejoinService.active;
            status.setText(RejoinService.status);
            start.setText(on ? "Stop" : "Start");
            start.setBackgroundTintList(ColorStateList.valueOf(on ? RED : YELLOW));
            start.setTextColor(on ? TEXT : 0xFF14171C);
            link.setEnabled(!on);
            apps.setEnabled(!on);
            root.setEnabled(!on);
            overlay.setVisibility(Settings.canDrawOverlays(MainActivity.this) ? View.GONE : View.VISIBLE);
            usage.setVisibility(ScreenWatch.allowed(MainActivity.this) ? View.GONE : View.VISIBLE);
            String lines = RejoinService.logText();
            if (!lines.contentEquals(log.getText())) log.setText(lines);
            handler.postDelayed(this, 500);
        }
    };

    @Override protected void onResume() { super.onResume(); refresh.run(); }

    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private Button button(String value, int background, int color) {
        Button view = new Button(this);
        view.setText(value);
        view.setAllCaps(false);
        view.setTextSize(16);
        view.setTextColor(color);
        view.setBackgroundTintList(ColorStateList.valueOf(background));
        view.setMinimumHeight(dp(52));
        return view;
    }

    private void add(LinearLayout page, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        page.addView(view, params);
    }

    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
