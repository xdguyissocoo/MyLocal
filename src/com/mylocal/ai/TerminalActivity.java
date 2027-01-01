package com.mylocal.ai;

import com.mylocal.ui.Ui;
import com.mylocal.mcp.*;
import com.mylocal.plugins.*;
import android.content.Intent;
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
    private PluginCommands pluginCommands;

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
        String[] cmds = {"plugins", "skills", "github help", "connector list", "mcp", "mcp tools", "ls", "pwd", "help", "clear"};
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
        append("MyLocal Device Terminal\nCommands run in Android's built-in shell (sandboxed to app permissions).\nTip: type 'ai <message>' to talk to " + engine.getModelName() + ", 'plugins' for Claude skills/plugins, 'github help' for GitHub, or 'mcp' for MCP.\n\n");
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
            append("  mcp         - MCP server status & help\n");
            append("  mcp add <url> [name] - connect an MCP server by URL\n");
            append("  mcp tools   - list tools · mcp call <tool> <args> - run a tool\n");
            append("Plugin, Claude Skill & GitHub terminal commands (no slash needed):\n");
            append("  plugins / plugin list   - list installed skills, commands, agents\n");
            append("  plugin install <url>    - install Claude skills/plugins from GitHub URL\n");
            append("  plugin open             - open the Plugins & Connectors UI\n");
            append("  skills [filter]         - list skills · skill <name> [args] - run skill\n");
            append("  agent <name> [args]     - run agent · /<name> [args] - run installed command\n");
            append("  github <op>             - repos, issues, read, ls, prs, search_repos…\n");
            append("  connector list / connector run <name> <input>\n");
            return;
        }
        if (cmd.equals("mcp") || cmd.startsWith("mcp ")) {
            runMcpCommand(cmd.substring(3).trim());
            return;
        }
        if (isTerminalPluginCommand(cmd)) {
            runPluginCommand(cmd);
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


    private PluginCommands pluginsCmd() {
        if (pluginCommands == null) pluginCommands = new PluginCommands(this);
        return pluginCommands;
    }

    private boolean isTerminalPluginCommand(String cmd) {
        String l = cmd.toLowerCase(java.util.Locale.US);
        if (l.equals("plugins") || l.startsWith("plugins ") || l.equals("plugin") || l.startsWith("plugin ")
                || l.equals("skills") || l.startsWith("skills ") || l.equals("skill") || l.startsWith("skill ")
                || l.equals("agent") || l.startsWith("agent ") || l.equals("github") || l.startsWith("github ")
                || l.equals("gh") || l.startsWith("gh ") || l.equals("connector") || l.startsWith("connector ")
                || l.equals("connectors")) return true;
        if (cmd.startsWith("/") && pluginsCmd().isPluginSlash(cmd)) return true;
        return false;
    }

    private void runPluginCommand(final String rawCmd) {
        append("Running plugin/skill command on background thread…\n");
        new Thread(new Runnable() { public void run() {
            String out;
            try {
                String slash = rawCmd.startsWith("/") ? rawCmd : ("/" + rawCmd);
                String trimmed = rawCmd.trim().toLowerCase(java.util.Locale.US);
                final boolean wantUi = trimmed.equals("plugin open") || trimmed.equals("plugins open") || trimmed.equals("plugin ui")
                        || trimmed.startsWith("plugin marketplace") || trimmed.equals("plugin connectors");
                PluginCommands.Opener opener = wantUi ? new PluginCommands.Opener() {
                    public void openPlugins(final String tab, final String installUrl, final String openMarketplace) {
                        runOnUiThread(new Runnable() { public void run() {
                            Intent i = new Intent(TerminalActivity.this, PluginsActivity.class);
                            i.putExtra("modelId", engine.getModelId());
                            if (tab != null) i.putExtra("tab", tab);
                            if (installUrl != null) i.putExtra("install_url", installUrl);
                            if (openMarketplace != null) i.putExtra("open_marketplace", openMarketplace);
                            startActivity(i);
                        }});
                    }
                } : null;
                out = pluginsCmd().runSlashSync(slash, engine, opener);
            } catch (Exception e) {
                out = "Error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            append("\n" + out + "\n\n");
        }}, "term-plugin").start();
    }

    private void runMcpCommand(final String sub) {
        new Thread(new Runnable() { public void run() {
            try {
                final McpManager m = McpManager.get(TerminalActivity.this);
                String s = sub == null ? "" : sub.trim();
                String sl = s.toLowerCase(java.util.Locale.US);
                String out;
                if (s.isEmpty() || sl.equals("help") || sl.equals("status")) {
                    out = m.statusSummaryText() + "\n\nTerminal MCP commands:\n"
                        + "  mcp list                 - list servers\n"
                        + "  mcp add <url> [name]     - add & connect server by URL\n"
                        + "  mcp connect [name]       - connect server(s)\n"
                        + "  mcp disconnect [name]    - disconnect server(s)\n"
                        + "  mcp remove <name>        - delete saved server\n"
                        + "  mcp tools                - list tools\n"
                        + "  mcp resources            - list resources\n"
                        + "  mcp read <uri>           - read a resource\n"
                        + "  mcp call <tool> [args]   - call tool (args: key=val or JSON)\n";
                } else if (sl.equals("list") || sl.equals("servers")) {
                    out = m.statusSummaryText();
                } else if (sl.startsWith("add ")) {
                    String arg = s.substring(4).trim();
                    String url = arg.split("\\s+")[0];
                    String name = arg.substring(url.length()).trim();
                    url = McpManager.normalizeUrl(url);
                    if (!McpManager.isValidHttpUrl(url)) {
                        out = "Invalid URL: " + url;
                    } else {
                        append("Connecting to " + url + " …\n");
                        McpServerConfig cfg = new McpServerConfig();
                        cfg.url = url;
                        cfg.name = name.isEmpty() ? url.replaceFirst("^https?://", "").split("/")[0] : name;
                        cfg.transport = "auto";
                        m.saveServer(cfg);
                        McpManager.ServerState st = m.connectNamedStateForId(cfg.id);
                        out = st.connected ? "✓ Connected to " + st.serverName + "\n" + st.statusMessage + "\nTools: " + toolNamesPreview(st)
                                : "✕ Failed: " + st.statusMessage;
                    }
                } else if (sl.equals("connect") || sl.startsWith("connect ")) {
                    String target = s.length() > 7 ? s.substring(7).trim() : "";
                    append("Connecting…\n");
                    out = m.connectNamedSync(target);
                } else if (sl.equals("disconnect") || sl.startsWith("disconnect ")) {
                    String target = s.length() > 10 ? s.substring(10).trim() : "";
                    out = m.disconnectNamed(target);
                } else if (sl.startsWith("remove ") || sl.startsWith("delete ")) {
                    String target = s.substring(s.indexOf(' ') + 1).trim().toLowerCase(java.util.Locale.US);
                    int n = 0;
                    for (McpServerConfig c : m.listServers()) {
                        if (c.name.toLowerCase(java.util.Locale.US).contains(target) || c.id.equalsIgnoreCase(target) || c.url.toLowerCase(java.util.Locale.US).contains(target)) {
                            m.deleteServer(c.id); n++;
                        }
                    }
                    out = n > 0 ? "Removed " + n + " server(s)." : "No saved server matched '" + target + "'.";
                } else if (sl.equals("tools") || sl.startsWith("tools ")) {
                    if (m.getAllConnectedTools().isEmpty()) m.connectAllEnabledSync(false, true);
                    out = m.toolsListText();
                } else if (sl.equals("resources")) {
                    if (m.getAllConnectedResources().isEmpty()) m.connectAllEnabledSync(false, true);
                    out = m.resourcesListText();
                } else if (sl.startsWith("read ")) {
                    String uri = s.substring(5).trim();
                    out = m.readResourceByUriSync(uri);
                } else if (sl.startsWith("call ") || sl.equals("call")) {
                    String rest = s.length() > 4 ? s.substring(4).trim() : "";
                    if (rest.isEmpty()) out = "Usage: mcp call <tool> [key=value args or JSON]";
                    else {
                        String toolRef = rest.split("\\s+")[0];
                        String args = rest.substring(toolRef.length()).trim();
                        McpModels.ToolResult r = m.callToolSync(toolRef, args, rest, true);
                        out = (r.isError ? "[error] " : "") + r.displayText();
                    }
                } else {
                    // Treat "mcp <tool> [args]" as shorthand for calling a tool
                    String toolRef = s.split("\\s+")[0];
                    String args = s.substring(toolRef.length()).trim();
                    McpModels.ToolResult r = m.callToolSync(toolRef, args, s, true);
                    out = (r.isError ? "[error] " : "") + r.displayText();
                }
                append(out + "\n\n");
            } catch (Exception e) {
                append("[MCP error: " + e.getMessage() + "]\n");
            }
        }}, "term-mcp").start();
    }

    private static String toolNamesPreview(McpManager.ServerState st) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (McpModels.ToolInfo ti : st.tools) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(ti.name);
            if (++n >= 10) { sb.append(", …"); break; }
        }
        return sb.length() == 0 ? "(none)" : sb.toString();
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
