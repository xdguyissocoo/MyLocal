package com.mylocal.ai;

import com.mylocal.ui.Ui;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;

public class TerminalActivity extends Activity {
    private TextView output;
    private ScrollView scroll;
    private EditText cmdInput;
    private Process shellProcess;
    private BufferedWriter writer;
    private final StringBuilder buffer = new StringBuilder();
    private volatile boolean running = false;
    private LocalModelEngine engine;
    private String modelId;

    private static final int MAX_BUF = 60000;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow(); w.setStatusBarColor(Color.BLACK); w.setNavigationBarColor(Color.BLACK);
        modelId = getIntent().getStringExtra("modelId");
        if (modelId == null) modelId = new Store(this).getActiveModelId();
        engine = new LocalModelEngine(this, modelId);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0A0F0D"));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(8), dp(10), dp(8));
        top.setBackgroundColor(Color.parseColor("#131B18"));

        TextView back = Ui.button(this, "←", Color.parseColor("#131B18"), Color.parseColor("#3DDC97"));
        back.setTextSize(20);
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); }});
        top.addView(back);

        TextView title = new TextView(this);
        title.setText(" Terminal (device shell)");
        title.setTextColor(Color.WHITE);
        title.setTypeface(Typeface.MONOSPACE, 1);
        title.setTextSize(14);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(title);

        TextView restart = Ui.button(this, "Restart", Color.parseColor("#24302E"), Color.WHITE);
        restart.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { stopShell(); startShell(); }});
        top.addView(restart);
        root.addView(top);

        scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextSize(13);
        output.setTextColor(Color.parseColor("#C8F7DC"));
        output.setPadding(dp(10), dp(10), dp(10), dp(10));
        output.setTextIsSelectable(true);
        scroll.addView(output);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Quick commands
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(dp(6), dp(4), dp(6), dp(4));
        String[] cmds = {"ls", "ls /sdcard", "pwd", "whoami", "uname -a", "df -h", "help", "clear"};
        for (final String c : cmds) {
            TextView qb = Ui.button(this, c, Color.parseColor("#1B2824"), Color.parseColor("#3DDC97"));
            qb.setTypeface(Typeface.MONOSPACE);
            qb.setTextSize(12);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), 0, dp(3), 0);
            qb.setLayoutParams(lp);
            qb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { runCommand(c); }});
            quick.addView(qb);
        }
        hsv.addView(quick);
        root.addView(hsv);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(Color.parseColor("#131B18"));
        inputRow.setPadding(dp(8), dp(6), dp(8), dp(8));

        TextView prompt = new TextView(this);
        prompt.setText("$ ");
        prompt.setTextColor(Color.parseColor("#3DDC97"));
        prompt.setTypeface(Typeface.MONOSPACE);
        inputRow.addView(prompt);

        cmdInput = new EditText(this);
        cmdInput.setHint("Type command (or 'ai <question>')…");
        cmdInput.setHintTextColor(Color.parseColor("#5A756B"));
        cmdInput.setTextColor(Color.parseColor("#E8FFF3"));
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setBackgroundColor(Color.TRANSPARENT);
        cmdInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        cmdInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    submitInput(); return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        inputRow.addView(cmdInput, ilp);

        TextView go = Ui.button(this, "Run", Color.parseColor("#3DDC97"), Color.BLACK);
        go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { submitInput(); }});
        inputRow.addView(go);
        root.addView(inputRow);

        setContentView(root);
        append("MyLocal Device Terminal\nCommands run in Android's built-in shell (sandboxed to app permissions).\nTip: type 'ai <message>' to talk to " + engine.getModelName() + " right in the terminal.\n\n");
        startShell();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private void submitInput() {
        String cmd = cmdInput.getText().toString();
        if (cmd.trim().isEmpty()) return;
        cmdInput.setText("");
        runCommand(cmd.trim());
    }

    public void runCommand(final String cmd) {
        append("$ " + cmd + "\n");
        if (cmd.equals("clear")) { buffer.setLength(0); output.setText(""); startShellIfNeeded(); return; }
        if (cmd.equals("help")) {
            append("Device shell commands work directly: ls, cd, cat, echo, mkdir, touch, cp, mv, rm, ps, etc.\n");
            append("Special terminal commands:\n  clear       - clear screen\n  ai <text>   - ask " + engine.getModelName() + " a question\n");
            return;
        }
        if (cmd.startsWith("ai ")) {
            String q = cmd.substring(3).trim();
            String ans = engine.generate(q);
            append(engine.getModelName() + ": " + ans + "\n");
            return;
        }
        if (!running) startShell();
        final String line = cmd + "\n";
        new Thread(new Runnable() { public void run() {
            try {
                writer.write(line);
                writer.flush();
            } catch (Exception e) { append("\n[Shell write error: " + e.getMessage() + "]\n"); }
        }}).start();
    }

    private void startShellIfNeeded() { if (!running) startShell(); }

    private void startShell() {
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh");
            pb.redirectErrorStream(true);
            shellProcess = pb.start();
            writer = new BufferedWriter(new OutputStreamWriter(shellProcess.getOutputStream()));
            running = true;
            final InputStream is = shellProcess.getInputStream();
            new Thread(new Runnable() { public void run() {
                try {
                    InputStreamReader r = new InputStreamReader(is);
                    char[] buf = new char[1024];
                    int n;
                    while ((n = r.read(buf)) != -1) {
                        final String s = new String(buf, 0, n);
                        append(s);
                    }
                } catch (Exception ignored) {}
                running = false;
            }}).start();
            // send initial prompt style config
            new Thread(new Runnable() { public void run() {
                try {
                    writer.write("export PS1=''\n"); writer.flush();
                } catch (Exception ignored) {}
            }}).start();
        } catch (Exception e) {
            append("[Failed to start shell: " + e.getMessage() + "]\n");
        }
    }

    private void stopShell() {
        running = false;
        try { if (writer != null) { writer.write("exit\n"); writer.flush(); writer.close(); } } catch (Exception ignored) {}
        try { if (shellProcess != null) shellProcess.destroy(); } catch (Exception ignored) {}
    }

    private void append(final String text) {
        runOnUiThread(new Runnable() { public void run() {
            buffer.append(text);
            if (buffer.length() > MAX_BUF) buffer.delete(0, buffer.length() - MAX_BUF);
            output.setText(buffer.toString());
            scroll.post(new Runnable() { public void run() { scroll.fullScroll(View.FOCUS_DOWN); }});
        }});
    }

    @Override protected void onDestroy() { super.onDestroy(); stopShell(); }
}
